package dev.comfyfluffy.caustica.extvk;

import java.io.IOException;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Tells which part of the renderer is at fault. It answers four different kinds of failure:
 * <ul>
 *   <li>an exception: counted and logged per module, with the step that was running;</li>
 *   <li>a native crash: the last step sits in a memory-mapped file, which the operating system still writes
 *       when the process dies; it is reported at the next launch;</li>
 *   <li>a freeze: a watchdog thread logs the step, the render thread's stack and the GPU's progress;</li>
 *   <li>a wrong or slow picture: {@code logs/caustica-extvk-status.txt} lists every module's state, timing and
 *       gauges, rewritten every few seconds.</li>
 * </ul>
 */
public final class ExtVkMonitor {
    public enum Module {
        DEVICE, SYNC, TEXTURES, MATERIALS, TERRAIN, ENTITIES, ACCEL, SKY, CACHE, TRACE, DLSS, EXPOSURE, DISPLAY,
        OVERLAY, HANDOFF, FRAME, PRESENT, FRAMEGEN, REFLEX
    }

    private enum State { WAITING, OK, OFF, ERROR }

    private static final class Entry {
        State state = State.WAITING;
        String note = "";
        String lastStep = "";
        String lastError = "";
        long runs;
        long errors;
        long lastFrame = -1;
        long windowNanos;
        long windowMax;
        double lastAverageMs;
        double lastMaxMs;
    }

    private static final int CRUMB_BYTES = 512;
    private static final int CRUMB_TEXT = 16;
    private static final byte RUNNING = 1;
    private static final long STALL_NANOS = 3_000_000_000L;
    private static final long STATUS_NANOS = 5_000_000_000L;

    private final ExtVkLog log;
    private final Path status;
    private final Map<Module, Entry> entries = new EnumMap<>(Module.class);
    private final Map<String, Supplier<String>> gauges = new LinkedHashMap<>();
    private final Map<String, byte[]> encoded = new ConcurrentHashMap<>();
    private final Thread renderThread;
    private final String previousStep;
    private MappedByteBuffer crumb;
    private volatile String step = "start";
    private volatile Module module = Module.DEVICE;
    private volatile long frameStart;
    private volatile Supplier<String> gpuProgress = () -> "unavailable";
    private volatile boolean closed;
    private long stepStart;
    private long frame;
    private long windowStart = System.nanoTime();
    private long windowFrames;
    private long windowFrameNanos;
    private long windowFrameMax;

    /** Must be created on the render thread. */
    ExtVkMonitor(Path gameDir, ExtVkLog log) {
        this.log = log;
        status = gameDir.resolve("logs").resolve("caustica-extvk-status.txt");
        renderThread = Thread.currentThread();
        for (Module m : Module.values()) {
            entries.put(m, new Entry());
        }
        previousStep = openBreadcrumb(gameDir.resolve("logs").resolve("caustica-extvk.breadcrumb"));
        if (previousStep != null) {
            log.warn("the previous session did not shut down cleanly; its last step was: " + previousStep);
        }
        Thread watchdog = new Thread(this::watch, "Caustica external Vulkan watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    /** Returns the last step of an earlier session that did not end cleanly, else null. */
    private String openBreadcrumb(Path file) {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
            boolean existed = channel.size() >= CRUMB_BYTES;
            crumb = channel.map(FileChannel.MapMode.READ_WRITE, 0, CRUMB_BYTES);
            String result = null;
            if (existed && crumb.get(12) == RUNNING) {
                int length = Math.max(0, Math.min(crumb.getInt(8), CRUMB_BYTES - CRUMB_TEXT));
                byte[] text = new byte[length];
                for (int i = 0; i < length; i++) {
                    text[i] = crumb.get(CRUMB_TEXT + i);
                }
                result = "frame " + crumb.getLong(0) + ", " + new String(text, StandardCharsets.UTF_8);
            }
            crumb.put(12, RUNNING);
            return result;
        } catch (IOException | RuntimeException e) {
            log.info("breadcrumb file unavailable: " + e);
            crumb = null;
            return null;
        }
    }

    /** Sorts the renderer's existing pass and stage names into modules. */
    public static Module classify(String label) {
        String l = label.toLowerCase(Locale.ROOT);
        if (l.contains("dlss") || l.contains("upscale") || l.contains("free-res")) return Module.DLSS;
        if (l.contains("radiance cache")) return Module.CACHE;
        if (l.contains("sky") || l.contains("cloud") || l.contains("night")) return Module.SKY;
        if (l.contains("exposure")) return Module.EXPOSURE;
        if (l.contains("outline") || l.contains("name tag") || l.contains("debug lines") || l.contains("glow")
                || l.contains("overlay")) return Module.OVERLAY;
        if (l.contains("waving") || l.contains("foliage") || l.contains("terrain") || l.contains("section")) return Module.TERRAIN;
        if (l.contains("tlas") || l.contains("blas")) return Module.ACCEL;
        if (l.contains("entity") || l.contains("entities")) return Module.ENTITIES;
        if (l.contains("trace")) return Module.TRACE;
        if (l.contains("copy composite")) return Module.HANDOFF;
        if (l.contains("bloom") || l.contains("display") || l.contains("map rt")) return Module.DISPLAY;
        if (l.contains("material") || l.contains("atlas")) return Module.MATERIALS;
        return Module.FRAME;
    }

    /**
     * Enters a step. Steps follow each other: entering one ends the previous one, which is how time is
     * attributed. Calls from other threads are ignored; their failures arrive through {@link #error}.
     */
    public void step(Module next, String label) {
        if (Thread.currentThread() != renderThread || closed) {
            return;
        }
        long now = System.nanoTime();
        finishStep(now);
        stepStart = now;
        module = next;
        step = label;
        entries.get(next).lastStep = label;
        writeBreadcrumb(next, label);
    }

    private void finishStep(long now) {
        if (stepStart == 0L) {
            return;
        }
        Entry e = entries.get(module);
        long nanos = now - stepStart;
        e.windowNanos += nanos;
        e.windowMax = Math.max(e.windowMax, nanos);
        stepStart = 0L;
    }

    private void writeBreadcrumb(Module m, String label) {
        MappedByteBuffer buffer = crumb;
        if (buffer == null) {
            return;
        }
        byte[] text = encoded.computeIfAbsent(m + ": " + label, s -> s.getBytes(StandardCharsets.UTF_8));
        int length = Math.min(text.length, CRUMB_BYTES - CRUMB_TEXT);
        buffer.putLong(0, frame);
        buffer.putInt(8, length);
        for (int i = 0; i < length; i++) {
            buffer.put(CRUMB_TEXT + i, text[i]);
        }
        if (encoded.size() > 4096) {
            encoded.clear(); // labels can contain sizes
        }
    }

    /** Marks a module as having done its work in this frame. */
    public void ok(Module m) {
        synchronized (entries) {
            Entry e = entries.get(m);
            e.runs++;
            e.lastFrame = frame;
            if (e.state != State.ERROR || e.runs - e.errors > 600) {
                if (e.state == State.WAITING) {
                    log.milestone(m + " works (frame " + frame + ", last step: " + e.lastStep + ")");
                }
                e.state = State.OK;
            }
        }
    }

    public void off(Module m, String reason) {
        synchronized (entries) {
            Entry e = entries.get(m);
            if (e.state != State.OFF) {
                log.info(m + " is off: " + reason);
            }
            e.state = State.OFF;
            e.note = reason;
        }
    }

    /** Why a module has not started yet; logged when the reason changes. */
    public void waiting(Module m, String reason) {
        synchronized (entries) {
            Entry e = entries.get(m);
            if (!reason.equals(e.note)) {
                e.note = reason;
                log.info(m + " is waiting: " + reason);
            }
        }
    }

    /** Safe from any thread. */
    public void error(Module m, String what, Throwable t) {
        long count;
        synchronized (entries) {
            Entry e = entries.get(m);
            e.state = State.ERROR;
            count = ++e.errors;
            e.lastError = what + (t == null ? "" : ": " + t);
        }
        // Full detail for the first few, then at 8, 16, 32... so that a failure per frame cannot flood the log.
        if (count <= 4 || Long.bitCount(count) == 1) {
            log.error(m + " error #" + count + " in frame " + frame + " on " + Thread.currentThread().getName() + ": " + what
                    + " (render thread was in " + module + ": " + step + ")", t);
        }
    }

    /** The module whose step is running, for exceptions that are caught far away from their cause. */
    public Module current() {
        return module;
    }

    public void gauge(String name, Supplier<String> value) {
        synchronized (entries) {
            gauges.put(name, value);
        }
    }

    void gpuProgress(Supplier<String> progress) {
        gpuProgress = progress;
    }

    void frameBegin() {
        frameStart = System.nanoTime();
        frame++;
    }

    /** The frame will not be finished; keeps the watchdog from reporting it as stuck. */
    void frameAborted() {
        frameStart = 0L;
    }

    void frameEnd() {
        long now = System.nanoTime();
        finishStep(now);
        long nanos = now - frameStart;
        frameStart = 0L;
        step = "between frames";
        windowFrames++;
        windowFrameNanos += nanos;
        windowFrameMax = Math.max(windowFrameMax, nanos);
        writeBreadcrumb(Module.FRAME, "between frames");
        if (now - windowStart >= STATUS_NANOS) {
            writeStatus(now);
        }
    }

    private void writeStatus(long now) {
        StringBuilder out = new StringBuilder(4096);
        double seconds = (now - windowStart) / 1.0e9;
        out.append(String.format(Locale.ROOT,
                "Caustica external Vulkan status%nframe %d | %.1f traced frames/s | render thread %.2f ms per frame (max %.2f)%n%n",
                frame, windowFrames / seconds, windowFrames == 0 ? 0.0 : windowFrameNanos / 1.0e6 / windowFrames, windowFrameMax / 1.0e6));
        out.append(String.format("%-10s %-8s %9s %8s %9s %9s  %s%n", "module", "state", "runs", "errors", "avg ms", "max ms", "last step / note"));
        StringBuilder problems = new StringBuilder();
        synchronized (entries) {
            for (Map.Entry<Module, Entry> pair : entries.entrySet()) {
                Entry e = pair.getValue();
                e.lastAverageMs = windowFrames == 0 ? 0 : e.windowNanos / 1.0e6 / windowFrames;
                e.lastMaxMs = e.windowMax / 1.0e6;
                e.windowNanos = e.windowMax = 0;
                String stale = e.state == State.OK && frame - e.lastFrame > 600 ? " (idle for " + (frame - e.lastFrame) + " frames)" : "";
                out.append(String.format(Locale.ROOT, "%-10s %-8s %9d %8d %9.3f %9.3f  %s%s%n", pair.getKey(), e.state, e.runs,
                        e.errors, e.lastAverageMs, e.lastMaxMs, e.state == State.OK || e.note.isEmpty() ? e.lastStep : e.note, stale));
                if (e.errors > 0) {
                    problems.append(pair.getKey()).append(": ").append(e.lastError).append(System.lineSeparator());
                }
            }
            out.append(System.lineSeparator());
            for (Map.Entry<String, Supplier<String>> gauge : gauges.entrySet()) {
                String value;
                try {
                    value = gauge.getValue().get();
                } catch (Throwable t) {
                    value = "failed: " + t;
                }
                out.append(gauge.getKey()).append(": ").append(value).append(System.lineSeparator());
            }
        }
        if (problems.length() > 0) {
            out.append(System.lineSeparator()).append("latest error per module:").append(System.lineSeparator()).append(problems);
        }
        windowStart = now;
        windowFrames = windowFrameNanos = windowFrameMax = 0;
        try {
            Path temp = status.resolveSibling(status.getFileName() + ".tmp");
            Files.writeString(temp, out, StandardCharsets.UTF_8);
            Files.move(temp, status, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // For example while the file is open in a viewer; the next one will get through.
        }
        if (frame < 3000 || frame / 3600 != (frame - 300) / 3600) {
            log.info("status\n" + out);
        }
    }

    private void watch() {
        long reported = 0L;
        while (!closed) {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                return;
            }
            long start = frameStart;
            if (start == 0L || start == reported || System.nanoTime() - start < STALL_NANOS) {
                continue;
            }
            reported = start;
            StringBuilder stack = new StringBuilder();
            for (StackTraceElement element : renderThread.getStackTrace()) {
                stack.append("\n    at ").append(element);
            }
            log.warn("frame " + frame + " has been stuck for over 3 seconds in " + module + ": " + step + " - see the log for details");
            log.info("GPU progress: " + gpuProgress());
            log.info("render thread:" + stack);
        }
    }

    String gpuProgress() {
        try {
            return gpuProgress.get();
        } catch (Throwable t) {
            return "unavailable: " + t;
        }
    }

    /** {@code clean} is false when the GPU state was lost, so the next launch still reports the last step. */
    void close(boolean clean) {
        if (closed) {
            return;
        }
        closed = true;
        gpuProgress = () -> "closed";
        if (crumb != null && clean) {
            crumb.put(12, (byte) 0);
            crumb.force();
        }
    }
}
