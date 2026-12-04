package dev.comfyfluffy.caustica.rt;

import dev.comfyfluffy.caustica.CausticaConfig;
import dev.comfyfluffy.caustica.CausticaMod;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import org.joml.Matrix4f;

/**
 * Snow and particle flicker diagnostics, always on and only counters on the render thread.
 *
 * <p>Every frame the particle capture reports what it kept and what it dropped. While it is snowing, or snow
 * particles are around, a summary goes to {@code logs/caustica-snow.log} every five seconds. Frames where
 * the camera stood still but the snow changed a lot are written down at once, with the reason. Debug views
 * 21 to 24 show and switch off the parts one by one.
 */
public final class RtSnowDiagnostics {
    public static final int VIEW_MASK = 21;          // which pixels are snow, rain and particles
    public static final int VIEW_NO_WEATHER_SNOW = 22;
    public static final int VIEW_NO_PARTICLES = 23;
    public static final int VIEW_KEEP_FAINT = 24;    // keep the faint quads that are normally dropped

    private static final long WINDOW_NANOS = 5_000_000_000L;
    private static final int MAX_EVENTS_PER_WINDOW = 12;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private RtSnowDiagnostics() {
    }

    public static int debugView() {
        return CausticaConfig.Rt.Composite.DEBUG_VIEW.value();
    }

    public static boolean skipWeatherSnow() {
        return debugView() == VIEW_NO_WEATHER_SNOW;
    }

    public static boolean skipParticles() {
        return debugView() == VIEW_NO_PARTICLES;
    }

    public static boolean keepFaint() {
        return debugView() == VIEW_KEEP_FAINT;
    }

    // ---- this frame ----
    private static boolean weatherWanted, weatherSkippedFull, particleLimitHit, bufferFullInParticles;
    private static int snowColumns, rainColumns, snowQuads, snowFaint, particleQuads, particleFaint;
    private static int snowParticles, particlesCulled, particlesCaptured;

    // ---- previous frame, to find changes while the camera stands still ----
    private static boolean havePrev, prevWeatherIn;
    private static int prevSnowQuads, prevSnowParticles;
    private static double prevX, prevY, prevZ;
    private static float prevFx, prevFy, prevFz;
    private static float prevRain;

    // ---- five-second window ----
    private static long windowStart;
    private static long frames, activeFrames, stillFrames;
    private static long sumSnowQuads, sumSnowFaint, sumParticleQuads, sumParticleFaint, sumSnowParticles, sumCulled;
    private static int minSnowQuads = Integer.MAX_VALUE, maxSnowQuads, maxSnowParticles, maxSnowColumns;
    private static long framesWeatherDropped, framesLimitHit, framesBufferFull;
    private static long snowJumps, weatherToggles, particleJumps, faintToggles;
    private static int events;
    private static float rainLevel;

    private static PrintWriter out;
    private static boolean openTried;

    /** Start of the particle capture of one frame. */
    public static void begin(float rain) {
        weatherWanted = rain > 0f;
        rainLevel = rain;
        weatherSkippedFull = particleLimitHit = bufferFullInParticles = false;
        snowColumns = rainColumns = snowQuads = snowFaint = particleQuads = particleFaint = 0;
        snowParticles = particlesCulled = particlesCaptured = 0;
    }

    /** One quad from RtParticleCapture: kept, or dropped because it is too faint. Weather snow columns each
     *  have their own cutoff, so while the snowfall fades some are dropped on purpose; that is not flicker. */
    public static void quad(boolean weatherSnow, boolean faint) {
        if (weatherSnow) {
            if (faint) snowFaint++; else snowQuads++;
        } else {
            if (faint) particleFaint++; else particleQuads++;
        }
    }

    public static void snowParticle() {
        snowParticles++;
    }

    public static void particleCulled() {
        particlesCulled++;
    }

    public static void particleLoopDone(int captured, int limit, boolean bufferFull) {
        particlesCaptured = captured;
        particleLimitHit = limit > 0 && captured >= limit;
        bufferFullInParticles = bufferFull;
    }

    /** The entity buffer was already full before the weather; it is captured before the particles. */
    public static void weatherDropped() {
        weatherSkippedFull = weatherWanted;
    }

    public static void weatherColumns(int snow, int rain) {
        snowColumns = snow;
        rainColumns = rain;
    }

    /** End of the particle capture. {@code viewRotation} is only read for the facing direction. */
    public static void end(double camX, double camY, double camZ, Matrix4f viewRotation) {
        try {
            analyse(camX, camY, camZ, viewRotation);
        } catch (Throwable t) {
            // Diagnostics must never stop rendering.
            CausticaMod.LOGGER.warn("Caustica snow diagnostics failed", t);
        }
    }

    private static void analyse(double camX, double camY, double camZ, Matrix4f viewRotation) {
        long now = System.nanoTime();
        if (windowStart == 0L) windowStart = now;
        // Third row of the view rotation = the camera's backward axis.
        float fx = viewRotation.m02(), fy = viewRotation.m12(), fz = viewRotation.m22();
        boolean weatherIn = snowQuads > 0;
        boolean active = weatherWanted || snowQuads + snowFaint > 0 || snowParticles > 0;
        frames++;
        if (active) {
            activeFrames++;
            sumSnowQuads += snowQuads;
            sumSnowFaint += snowFaint;
            sumParticleQuads += particleQuads;
            sumParticleFaint += particleFaint;
            sumSnowParticles += snowParticles;
            sumCulled += particlesCulled;
            minSnowQuads = Math.min(minSnowQuads, snowQuads);
            maxSnowQuads = Math.max(maxSnowQuads, snowQuads);
            maxSnowParticles = Math.max(maxSnowParticles, snowParticles);
            maxSnowColumns = Math.max(maxSnowColumns, snowColumns);
            if (weatherSkippedFull) {
                framesWeatherDropped++;
                event("WEATHER_DROPPED", "the entity buffer was full before the weather was captured; no snow and rain this frame"
                        + " (particles kept " + particlesCaptured + ")");
            }
            if (particleLimitHit) framesLimitHit++;
            if (bufferFullInParticles) framesBufferFull++;
        }
        if (havePrev && active) {
            double move = Math.sqrt((camX - prevX) * (camX - prevX) + (camY - prevY) * (camY - prevY) + (camZ - prevZ) * (camZ - prevZ));
            float turn = 1f - (fx * prevFx + fy * prevFy + fz * prevFz);
            boolean still = move < 0.02 && turn < 2e-5f && Math.abs(rainLevel - prevRain) < 0.01f;
            if (still) {
                stillFrames++;
                if (weatherIn != prevWeatherIn && weatherWanted) {
                    weatherToggles++;
                    event("WEATHER_TOGGLE", "weather snow " + (weatherIn ? "came back" : "vanished") + " with the camera standing still"
                            + " (quads " + prevSnowQuads + " -> " + snowQuads + ", faint " + snowFaint + ", buffer full " + weatherSkippedFull + ")");
                }
                int d = Math.abs(snowQuads - prevSnowQuads);
                if (weatherIn && prevWeatherIn && d > Math.max(8, prevSnowQuads / 5)) {
                    snowJumps++;
                    event("SNOW_JUMP", "weather snow quads " + prevSnowQuads + " -> " + snowQuads + " with the camera standing still"
                            + " (columns " + snowColumns + ", faint dropped " + snowFaint + ")");
                }
                if (snowFaint > 0 && d > 0) faintToggles++;
                int dp = Math.abs(snowParticles - prevSnowParticles);
                if (dp > Math.max(6, prevSnowParticles / 3)) {
                    particleJumps++;
                    event("SNOW_PARTICLE_JUMP", "snow particles " + prevSnowParticles + " -> " + snowParticles + " with the camera standing still"
                            + " (limit hit " + particleLimitHit + ", buffer full " + bufferFullInParticles + ")");
                }
            }
        }
        havePrev = true;
        prevWeatherIn = weatherIn;
        prevSnowQuads = snowQuads;
        prevSnowParticles = snowParticles;
        prevX = camX; prevY = camY; prevZ = camZ;
        prevFx = fx; prevFy = fy; prevFz = fz;
        prevRain = rainLevel;
        if (now - windowStart >= WINDOW_NANOS) {
            if (activeFrames > 0) summary();
            resetWindow(now);
        }
    }

    private static void summary() {
        long n = Math.max(1, activeFrames);
        StringBuilder s = new StringBuilder(512);
        s.append("SUMMARY ").append(activeFrames).append('/').append(frames).append(" frames with snow, ").append(stillFrames).append(" still")
                .append(" | rain level ").append(String.format("%.2f", rainLevel))
                .append(" | weather snow quads avg ").append(sumSnowQuads / n).append(" min ").append(minSnowQuads == Integer.MAX_VALUE ? 0 : minSnowQuads)
                .append(" max ").append(maxSnowQuads).append(", columns max ").append(maxSnowColumns)
                .append(", faint dropped avg ").append(sumSnowFaint / n)
                .append(" | snow particles avg ").append(sumSnowParticles / n).append(" max ").append(maxSnowParticles)
                .append(" | particle quads avg ").append(sumParticleQuads / n).append(", faint dropped avg ").append(sumParticleFaint / n)
                .append(", culled avg ").append(sumCulled / n)
                .append(" | frames: weather dropped ").append(framesWeatherDropped).append(", particle limit hit ").append(framesLimitHit)
                .append(", buffer full ").append(framesBufferFull)
                .append(" | still camera: weather toggles ").append(weatherToggles).append(", snow jumps ").append(snowJumps)
                .append(", faint changes ").append(faintToggles).append(", snow particle jumps ").append(particleJumps)
                .append(" | maxParticles ").append(CausticaConfig.Rt.Entities.MAX_PARTICLES.value())
                .append(", debugView ").append(debugView())
                .append(", RR ").append(rr());
        write(s.toString());
        String verdict = verdict();
        if (verdict != null) write("LIKELY " + verdict);
    }

    /** The most likely cause in this window, or null when nothing stood out. */
    private static String verdict() {
        if (framesWeatherDropped > 0) {
            return "cause 1: the entity buffer fills up and the whole weather snow is left out in " + framesWeatherDropped + " frames";
        }
        if (weatherToggles + snowJumps > 0) {
            return "cause 2: weather snow quads change while the camera stands still (" + (weatherToggles + snowJumps)
                    + " times); compare debug view 24, which keeps faint quads";
        }
        if (particleJumps > 0 || framesLimitHit > activeFrames / 4) {
            return "cause 4: snow particles come and go (" + particleJumps + " jumps, limit hit in " + framesLimitHit + " frames)";
        }
        if (activeFrames > 0 && sumSnowQuads > 0) {
            return "no geometry change found: if the snow still flickers, it is the shading or DLSS-RR (weather snow has no motion vectors);"
                    + " compare debug views 21 and 22";
        }
        return null;
    }

    private static String rr() {
        try {
            return String.valueOf(dev.comfyfluffy.caustica.rt.pipeline.RtDlssRr.enabled());
        } catch (Throwable t) {
            return "?";
        }
    }

    private static void resetWindow(long now) {
        windowStart = now;
        frames = activeFrames = stillFrames = 0;
        sumSnowQuads = sumSnowFaint = sumParticleQuads = sumParticleFaint = sumSnowParticles = sumCulled = 0;
        minSnowQuads = Integer.MAX_VALUE;
        maxSnowQuads = maxSnowParticles = maxSnowColumns = 0;
        framesWeatherDropped = framesLimitHit = framesBufferFull = 0;
        snowJumps = weatherToggles = particleJumps = faintToggles = 0;
        events = 0;
    }

    private static void event(String kind, String text) {
        if (events++ < MAX_EVENTS_PER_WINDOW) {
            write(kind + " " + text);
        } else if (events == MAX_EVENTS_PER_WINDOW + 1) {
            write("(more events in this window are not written; see the summary)");
        }
    }

    private static void write(String line) {
        PrintWriter w = writer();
        if (w == null) return;
        w.println(LocalTime.now().format(TIME) + " " + line);
        w.flush();
    }

    private static PrintWriter writer() {
        if (out != null || openTried) return out;
        openTried = true;
        try {
            Path logs = net.minecraft.client.Minecraft.getInstance().gameDirectory.toPath().resolve("logs");
            Files.createDirectories(logs);
            Path file = logs.resolve("caustica-snow.log");
            if (Files.exists(file)) {
                Files.move(file, logs.resolve("caustica-snow.prev.log"), StandardCopyOption.REPLACE_EXISTING);
            }
            out = new PrintWriter(Files.newBufferedWriter(file, StandardCharsets.UTF_8), false);
            out.println("Caustica snow diagnostics. Lines: SUMMARY every 5 s while it snows or snow particles are around;"
                    + " WEATHER_DROPPED / WEATHER_TOGGLE / SNOW_JUMP / SNOW_PARTICLE_JUMP at once; LIKELY = the most likely cause.");
            out.println("Debug views: 21 = which pixels are weather snow (red), particles (green), rain (blue), dim = no motion vector;"
                    + " 22 = no weather snow; 23 = no particles; 24 = keep faint quads.");
            CausticaMod.LOGGER.info("Caustica snow diagnostics are written to {}", file);
        } catch (IOException | RuntimeException e) {
            CausticaMod.LOGGER.warn("Caustica snow diagnostics: cannot open the log", e);
            out = null;
        }
        return out;
    }
}
