package dev.comfyfluffy.caustica.extvk;

import org.lwjgl.Version;

import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Entry point of the external Vulkan path: ray tracing for game versions (or settings) that render with OpenGL.
 *
 * <p>What a port has to provide, all on the render thread:
 * <ol>
 *   <li>{@link #start} once the game's OpenGL context exists, and only if the game really uses OpenGL;</li>
 *   <li>a {@link Blocks} implementation and {@link #tick} once per client tick;</li>
 *   <li>{@link #render} after the world is drawn and before the hand and the interface;</li>
 *   <li>{@link #worldClosed} when leaving a world and {@link #stop} before the OpenGL context goes away.</li>
 * </ol>
 * Nothing here may throw into the game. Any failure is logged with its stage and turns the feature off until
 * the next launch; the game then simply shows its own picture.
 */
public final class ExtVk {
    /**
     * The external Vulkan path is parked: kept in the source, never started. While true, nothing here runs,
     * whatever caustica-extvk.properties says; the game behaves as if the feature did not exist. See
     * ports/PARKED.md for its state and how to resume.
     */
    public static final boolean PARKED = false;

    /** Reads one block of the loaded world. */
    @FunctionalInterface
    public interface Blocks {
        /** 0 for "nothing to trace", otherwise {@link ExtVkMesh#cell}. */
        int cell(int x, int y, int z);
    }

    private static final int CELLS_PER_TICK = 16_384;
    /** Rescan once the camera is this far from the middle of the last scan. */
    private static final int MOVE_LIMIT = 12;

    private static ExtVkSettings settings;
    private static ExtVkLog log;
    private static ExtVkCrashGuard guard;
    private static ExtVkDevice device;
    private static ExtVkRenderer renderer;
    private static ExtVkMonitor monitor;
    private static ExtVkCore core;
    private static ExtVkPresenter presenter;
    private static ExecutorService mesher;
    private static Thread renderThread;
    private static boolean fullArmed;
    private static boolean fullFailed;
    private static boolean started;
    private static boolean active;

    // Scan state.
    private static int[] grid;
    private static int sizeXz;
    private static int sizeY;
    private static int scanX;
    private static int scanY;
    private static int scanZ;
    private static int cursor = -1;
    private static int centerX;
    private static int centerY;
    private static int centerZ;
    private static boolean haveCenter;
    private static int ticksSinceScan;
    private static CompletableFuture<ExtVkMesh> meshing;
    /** Bumped when leaving a world, so a mesh that finishes late is dropped. */
    private static int worldGeneration;
    private static int meshGeneration;
    private static boolean sceneIsCurrent;

    private ExtVk() {
    }

    /** The preview renderer (test and voxel modes) is running. */
    public static boolean active() {
        return active;
    }

    /** The device for the full renderer, or null when that mode is not running. */
    public static ExtVkCore core() {
        return core;
    }

    /** Shows the game's picture through Vulkan; null when the game presents with OpenGL. */
    private static volatile boolean hdrPresenting;

    /** The Vulkan presenter shows HDR10 right now; the ray tracer then also writes its PQ image. */
    public static boolean hdrPresenting() {
        return hdrPresenting;
    }

    static void hdrPresenting(boolean on) {
        hdrPresenting = on;
    }

    /** HDR: called by the ray tracer after its display pass, with its PQ image (render thread). */
    public static void hdrCopy(org.lwjgl.vulkan.VkCommandBuffer cmd, long image, int w, int h) {
        ExtVkPresenter p = presenter;
        if (p != null && hdrPresenting) {
            p.copyHdr(cmd, image, w, h);
        }
    }

    /** HDR: the game's picture right after the ray traced world went in (render thread). */
    public static void hdrCaptureWorld(int framebuffer, int w, int h) {
        ExtVkPresenter p = presenter;
        if (p != null && hdrPresenting) {
            p.captureWorld(framebuffer, w, h);
        }
    }

    public static ExtVkPresenter presenter() {
        return presenter;
    }

    /** The full renderer runs on a device that can present to windows. */
    static boolean canPresent() {
        return core != null && device != null && device.presentable();
    }

    /** Takes over presenting for {@code window}, which must have no OpenGL context. Throws on failure. */
    static ExtVkPresenter createPresenter(long window) {
        if (!canPresent()) {
            throw new IllegalStateException("the Vulkan device cannot present");
        }
        guard.arm("creating the Vulkan swapchain");
        try {
            presenter = new ExtVkPresenter(device, core, settings, log, monitor, window);
        } finally {
            guard.disarm();
        }
        return presenter;
    }

    /**
     * Ends everything started so far as if the game had never started it, so that {@link #start} can run again
     * later (with the game's own OpenGL context). Only before the first frame.
     */
    static void stopForRestart(String why) {
        if (log != null) {
            log.warn("starting over without Vulkan presenting: " + why);
        }
        stop();
        presenter = null;
        monitor = null;
        core = null;
        device = null;
        renderer = null;
        guard = null;
        fullFailed = false;
        fullArmed = false;
        active = false;
        started = false;
    }

    /** Like {@code core() != null}, for callers that must not load more classes than this one. */
    public static boolean fullStarted() {
        return core != null;
    }

    /** Present whenever the full renderer was started, also after it failed. */
    public static ExtVkMonitor monitor() {
        return monitor;
    }

    /** Whether the user switched a module of the full renderer off. Always false in other modes. */
    public static boolean disabled(String module) {
        return core != null && settings.disabled(module);
    }

    /**
     * @param fullRenderer whether this port can run the full renderer on {@link #core()}
     * @param description  game version, loader and renderer, for the log
     * @param mirror       receives the few messages that belong in the game's own log
     */
    public static void start(Path gameDir, boolean fullRenderer, String description, Consumer<String> mirror) {
        if (started) {
            return;
        }
        started = true;
        renderThread = Thread.currentThread();
        if (PARKED) {
            return;
        }
        try {
            settings = ExtVkSettings.load(gameDir);
            if (!settings.enabled) {
                return;
            }
            log = ExtVkLog.open(gameDir, mirror);
            log.stage("start");
            log.info(description);
            log.info("settings: " + settings);
            log.info("Java " + Runtime.version() + ", LWJGL " + Version.getVersion() + ", "
                    + System.getProperty("os.name") + " " + System.getProperty("os.arch"));
            int stackKb = org.lwjgl.system.MemoryStack.stackGet().getSize() / 1024;
            log.info("LWJGL stack " + stackKb + " KB on this thread");
            if (stackKb < 512) {
                // Creating the Vulkan instance lists every GPU's extensions on this stack (about 65 KB per GPU).
                log.warn("the LWJGL stack is small (" + stackKb + " KB); with two GPUs Vulkan start-up runs out of it."
                        + " Add -Dorg.lwjgl.system.stackSize=1024 to the game's JVM arguments if it fails");
            }
            if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
                log.warn("only Windows is supported for now; not starting");
                return;
            }
            boolean full = settings.mode == ExtVkSettings.Mode.CAUSTICA;
            if (full && !fullRenderer) {
                log.warn("mode=caustica is not available in this game version yet; use mode=test or mode=voxel");
                return;
            }
            if (full) {
                monitor = new ExtVkMonitor(gameDir, log);
            }
            guard = new ExtVkCrashGuard(gameDir);
            String crash = guard.previousCrash();
            if (crash != null) {
                log.warn("the last launch ended during '" + crash
                        + "'. Not starting; delete config/caustica-extvk.crashguard to try again");
                guard = null;
                return;
            }
            if (!guard.arm("start")) {
                log.warn("the crash guard file cannot be written; not starting");
                guard = null;
                return;
            }
            guard.update("opengl-capabilities");
            ExtVkGl.Identity identity = ExtVkGl.probe(log);
            guard.update("vulkan-device");
            device = ExtVkDevice.create(identity, settings.validation, full, settings, log);
            if (full) {
                monitor.ok(ExtVkMonitor.Module.DEVICE);
                guard.update("sharing-self-test");
                core = new ExtVkCore(device, settings, log, monitor);
                log.stage("waiting-for-world");
                guard.disarm();
                return;
            }
            guard.update("pipeline");
            renderer = new ExtVkRenderer(device, settings, log);
            mesher = Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "Caustica external Vulkan mesher");
                thread.setDaemon(true);
                return thread;
            });
            active = true;
            log.stage("waiting-for-world");
            // Sitting in the menu is safe; the guard is armed again for the first frames.
            guard.disarm();
        } catch (Throwable t) {
            fail("start-up failed", t);
        }
    }

    /** Scans a few blocks per call and hands finished scans to the meshing thread. */
    public static void tick(Blocks blocks, double cameraX, double cameraY, double cameraZ) {
        if (!active) {
            return;
        }
        try {
            takeMesh();
            int x = (int) Math.floor(cameraX);
            int y = (int) Math.floor(cameraY);
            int z = (int) Math.floor(cameraZ);
            if (settings.mode == ExtVkSettings.Mode.TEST) {
                if (!sceneIsCurrent && !renderer.buildingScene()) {
                    armForFirstFrames();
                    renderer.setMesh(ExtVkMesh.testScene(x, y - 2, z + 4));
                    sceneIsCurrent = true;
                }
                return;
            }
            ticksSinceScan++;
            if (cursor < 0 && meshing == null && !renderer.buildingScene()) {
                boolean moved = !haveCenter || Math.abs(x - centerX) > MOVE_LIMIT || Math.abs(y - centerY) > MOVE_LIMIT
                        || Math.abs(z - centerZ) > MOVE_LIMIT;
                if (moved || ticksSinceScan >= settings.rescanTicks) {
                    beginScan(x, y, z);
                }
            }
            if (cursor >= 0) {
                scan(blocks);
            }
        } catch (Throwable t) {
            fail("scanning the world failed", t);
        }
    }

    private static void beginScan(int x, int y, int z) {
        sizeXz = settings.radius * 2;
        sizeY = settings.height * 2;
        grid = new int[sizeXz * sizeXz * sizeY];
        centerX = x;
        centerY = y;
        centerZ = z;
        haveCenter = true;
        scanX = x - settings.radius;
        scanY = y - settings.height;
        scanZ = z - settings.radius;
        cursor = 0;
        ticksSinceScan = 0;
    }

    private static void scan(Blocks blocks) {
        int end = Math.min(grid.length, cursor + CELLS_PER_TICK);
        int layer = sizeXz * sizeXz;
        for (; cursor < end; cursor++) {
            grid[cursor] = blocks.cell(scanX + cursor % sizeXz, scanY + cursor / layer, scanZ + cursor / sizeXz % sizeXz);
        }
        if (cursor < grid.length) {
            return;
        }
        cursor = -1;
        int[] cells = grid;
        grid = null; // the mesher owns it now
        int sx = sizeXz;
        int sy = sizeY;
        int ox = scanX;
        int oy = scanY;
        int oz = scanZ;
        meshGeneration = worldGeneration;
        meshing = CompletableFuture.supplyAsync(() -> ExtVkMesh.fromGrid(cells, sx, sy, sx, ox, oy, oz), mesher);
    }

    private static void takeMesh() {
        if (meshing == null || !meshing.isDone() || renderer.buildingScene()) {
            return;
        }
        ExtVkMesh mesh = meshing.join();
        meshing = null;
        if (meshGeneration != worldGeneration) {
            return;
        }
        armForFirstFrames();
        renderer.setMesh(mesh);
        sceneIsCurrent = true;
    }

    private static void armForFirstFrames() {
        if (renderer.frames() < ExtVkRenderer.CAREFUL_FRAMES && !guard.arm("first-frames")) {
            throw new IllegalStateException("the crash guard file cannot be written");
        }
    }

    /**
     * Replaces (part of) the game's picture.
     *
     * @param inverseViewProjection inverse of projection * view rotation (no translation), column-major
     * @param texture               OpenGL name of the RGBA8 colour texture the world was drawn into
     */
    public static void render(float[] inverseViewProjection, double cameraX, double cameraY, double cameraZ,
                              int texture, int width, int height) {
        if (!active || !sceneIsCurrent) {
            return;
        }
        for (float value : inverseViewProjection) {
            if (!Float.isFinite(value)) {
                return;
            }
        }
        try {
            boolean drawn = renderer.render(inverseViewProjection, cameraX, cameraY, cameraZ, texture, width, height);
            if (drawn && renderer.frames() == ExtVkRenderer.CAREFUL_FRAMES) {
                guard.disarm();
                log.milestone("the first " + ExtVkRenderer.CAREFUL_FRAMES + " frames finished without errors");
            }
        } catch (Throwable t) {
            fail("rendering failed", t);
        }
    }

    /** Stops showing the old world. Safe to call when no world is open. */
    public static void worldClosed() {
        if (!active || !sceneIsCurrent && !haveCenter) {
            return;
        }
        worldGeneration++;
        cursor = -1;
        grid = null;
        haveCenter = false;
        sceneIsCurrent = false;
        renderer.clearScene();
        guard.disarm();
        log.info("world closed");
    }

    /** Full renderer: guards the first frames, like the preview does on its own. */
    public static void fullFrameStarting() {
        if (core != null && core.frames() < ExtVkRenderer.CAREFUL_FRAMES && !fullArmed) {
            if (!guard.arm("full renderer, first frames (see caustica-extvk.log for the last step)")) {
                throw new IllegalStateException("the crash guard file cannot be written");
            }
            fullArmed = true;
            log.stage("full-first-frames");
        }
    }

    /** No world is open, so nothing risky is going on; the guard is armed again with the next world. */
    public static void fullIdle() {
        if (fullArmed) {
            fullArmed = false;
            guard.disarm();
        }
    }

    public static void fullFrameFinished() {
        if (fullArmed && core != null && core.frames() >= ExtVkRenderer.CAREFUL_FRAMES) {
            fullArmed = false;
            guard.disarm();
            log.stage("full-running");
            log.milestone("the first " + ExtVkRenderer.CAREFUL_FRAMES + " frames of the full renderer were submitted and shown without errors");
        }
    }

    /**
     * Ends the full renderer for this session; the game's own picture is shown again. Nothing is freed here: the
     * renderer's objects still exist, and after a failure the GPU may still be using them.
     */
    public static void failFull(String what, Throwable t) {
        if (core == null || fullFailed) {
            return;
        }
        fullFailed = true;
        core.markUnrecoverable();
        monitor.frameAborted();
        log.info("GPU progress at the failure: " + monitor.gpuProgress());
        monitor.error(monitor.current(), what, t);
        log.failure("full renderer stopped: " + what, t);
        fullArmed = false;
        guard.disarm();
    }

    public static boolean fullFailed() {
        return fullFailed;
    }

    public static void stop() {
        if (log == null) {
            return;
        }
        if (active && Thread.currentThread() != renderThread) {
            // Without the OpenGL context nothing can be freed safely; the driver does it when the game exits.
            log.info("stop requested from another thread; leaving the resources to the driver");
            active = false;
            guard.disarm();
        } else if (core != null && Thread.currentThread() != renderThread) {
            log.info("stop requested from another thread; leaving the resources to the driver");
            guard.disarm();
        } else if (active || core != null) {
            log.stage("shutdown");
            try {
                release();
            } catch (Throwable t) {
                log.info("cleanup failed, the driver frees the rest: " + t); // must not stop the game from closing
            }
        }
        if (monitor != null) {
            monitor.close(!fullFailed); // also when the feature never got past the crash guard
        }
        log.info("stopped");
        log.close();
        log = null;
    }

    private static void fail(String what, Throwable t) {
        if (log != null) {
            log.failure(what, t);
        }
        try {
            release();
        } catch (Throwable inner) {
            if (log != null) {
                log.info("cleanup after the failure also failed: " + inner);
            }
        }
    }

    private static void release() {
        active = false;
        sceneIsCurrent = false;
        cursor = -1;
        grid = null;
        meshing = null;
        if (mesher != null) {
            mesher.shutdownNow();
            mesher = null;
        }
        boolean cleanEnd = !fullFailed;
        try {
            if (presenter != null) {
                cleanEnd &= presenter.destroy();
                presenter = null;
            }
            if (core != null) {
                cleanEnd &= core.shutdown();
                if (cleanEnd && device != null) {
                    device.destroy();
                }
                core = null;
            } else if (renderer != null) {
                boolean clean = renderer.shutdown();
                renderer = null;
                if (clean && device != null) {
                    device.destroy();
                }
            } else if (device != null) {
                device.destroy();
            }
            device = null;
        } finally {
            // Java is still running, so this was not a crash.
            if (guard != null) {
                guard.disarm();
            }
            if (monitor != null) {
                monitor.close(cleanEnd);
            }
        }
    }
}
