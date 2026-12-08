package dev.comfyfluffy.caustica.forge;

import dev.comfyfluffy.caustica.CausticaMod;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

import java.util.Locale;

/**
 * GPU time of the game's own OpenGL world (from the sky stage to the end of the level, before the ray traced
 * picture replaces it), shown in the external Vulkan status. Timestamps are read once available, never waited
 * for. The GPU also runs the ray tracer at the same time, so this is an upper bound. Diagnostics only.
 *
 * <p>Split into the level stages so the single "game OpenGL world gpu" number can be attributed: the game's
 * world is covered by the traced picture, so knowing which stage still costs milliseconds is what decides what
 * may be dropped. One {@code GL_TIME_ELAPSED} query per stage, never nested, never waited for: a stage whose
 * previous result is not back yet is simply not measured this frame.
 */
final class GlWorldTimer {
    private static final int RING = 8;
    /** GL_TIME_ELAPSED; the LWJGL class this build links against does not expose the name. */
    private static final int TIME_ELAPSED = 0x88BF;
    private static final int[] START = new int[RING];
    private static final int[] END = new int[RING];
    private static final boolean[] PENDING = new boolean[RING];
    private static int slot;
    private static boolean open;
    private static boolean ready;
    private static boolean failed;
    private static double sumMs;
    private static double maxMs;
    private static int count;
    private static long windowStart = System.nanoTime();
    private static volatile String text = "no samples yet";

    // Per-stage split: intervals between consecutive level stages (see ExtVkBridge.stageIndex).
    // Interval i is what the game draws after level stage i fires (1.20.1 order: sky, solid, cutout mipped, cutout,
    // entities, block entities, translucent, tripwire, particles, then clouds and weather, then the rest).
    static final String[] STAGES = {"solid", "cutoutMipped", "cutout", "entities", "blockEntities",
            "translucent", "tripwire", "particles", "cloudsWeather", "late"};
    private static final int[] STAGE_QUERY = new int[STAGES.length];
    private static final boolean[] STAGE_PENDING = new boolean[STAGES.length];
    private static int openStage = -1;
    private static boolean stageReady;
    private static boolean stageFailed;
    private static final double[] STAGE_SUM = new double[STAGES.length];
    private static final double[] STAGE_MAX = new double[STAGES.length];
    private static final int[] STAGE_COUNT = new int[STAGES.length];
    private static long stageWindowStart = System.nanoTime();
    private static volatile String stageText = "no samples yet";

    private GlWorldTimer() {
    }

    /** RenderLevelStageEvent AFTER_SKY. */
    static void worldStart() {
        if (failed) {
            return;
        }
        try {
            if (!ready) {
                GL15.glGenQueries(START);
                GL15.glGenQueries(END);
                ready = true;
                var monitor = dev.comfyfluffy.caustica.extvk.ExtVk.monitor();
                if (monitor != null) {
                    monitor.gauge("game OpenGL world gpu", () -> text);
                    monitor.gauge("game OpenGL world stages", () -> stageText);
                    monitor.gauge("GL stages skipped", GlWorldSkip::text);
                }
            }
            collect();
            open = false;
            if (PENDING[slot]) {
                return; // results of this slot not back yet: skip a frame rather than wait
            }
            GL33.glQueryCounter(START[slot], GL33.GL_TIMESTAMP);
            open = true;
        } catch (Throwable t) {
            failed = true;
            CausticaMod.LOGGER.warn("[Caustica] timing the game's OpenGL world is not possible", t);
        }
    }

    /** RenderLevelStageEvent AFTER_LEVEL, before the ray traced picture. */
    static void worldEnd() {
        if (open && !failed) {
            open = false;
            GL33.glQueryCounter(END[slot], GL33.GL_TIMESTAMP);
            PENDING[slot] = true;
            slot = (slot + 1) % RING;
        }
        endStage();
        collectStages();
    }

    /**
     * A level stage begins: close the running interval and open the next one. Must run before any other listener
     * of that stage, so what it measures is everything the stage draws.
     */
    static void stage(int boundary) {
        if (stageFailed || failed) {
            return;
        }
        try {
            if (!stageReady) {
                int[] one = new int[1];
                for (int i = 0; i < STAGE_QUERY.length; i++) {
                    GL15.glGenQueries(one);
                    STAGE_QUERY[i] = one[0];
                }
                stageReady = true;
            }
            endStage();
            if (boundary >= 0 && boundary < STAGES.length) {
                beginStage(boundary);
            }
        } catch (Throwable t) {
            stageFailed = true;
            CausticaMod.LOGGER.warn("[Caustica] timing the game's OpenGL world stages is not possible", t);
        }
    }

    /** A frame that never reached AFTER_LEVEL (world load) must not leave a query running. */
    static void reset() {
        if (openStage >= 0) {
            openStage = -1;
            try {
                GL15.glEndQuery(TIME_ELAPSED);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void beginStage(int index) {
        if (STAGE_PENDING[index]) {
            return; // previous result of this stage is still on its way: skip one frame
        }
        GL15.glBeginQuery(TIME_ELAPSED, STAGE_QUERY[index]);
        openStage = index;
    }

    private static void endStage() {
        if (openStage < 0) {
            return;
        }
        int index = openStage;
        openStage = -1;
        GL15.glEndQuery(TIME_ELAPSED);
        STAGE_PENDING[index] = true;
    }

    private static void collectStages() {
        for (int i = 0; i < STAGE_QUERY.length; i++) {
            if (!STAGE_PENDING[i] || GL15.glGetQueryObjecti(STAGE_QUERY[i], GL15.GL_QUERY_RESULT_AVAILABLE) == 0) {
                continue;
            }
            STAGE_PENDING[i] = false;
            double ms = GL33.glGetQueryObjecti64(STAGE_QUERY[i], GL15.GL_QUERY_RESULT) / 1e6;
            if (ms >= 0 && ms < 1000) {
                STAGE_SUM[i] += ms;
                STAGE_MAX[i] = Math.max(STAGE_MAX[i], ms);
                STAGE_COUNT[i]++;
            }
        }
        long now = System.nanoTime();
        if (now - stageWindowStart > 1_000_000_000L) {
            int frames = 0;
            for (int c : STAGE_COUNT) {
                frames = Math.max(frames, c);
            }
            if (frames > 0) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < STAGES.length; i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    sb.append(STAGES[i]).append(' ');
                    if (STAGE_COUNT[i] == 0) {
                        sb.append("n/a");
                    } else {
                        sb.append(String.format(Locale.ROOT, "%.2f", STAGE_SUM[i] / STAGE_COUNT[i]))
                          .append('/').append(String.format(Locale.ROOT, "%.1f", STAGE_MAX[i]));
                    }
                }
                sb.append(String.format(Locale.ROOT, " (avg/max ms over %d frames)", frames));
                stageText = sb.toString();
            }
            java.util.Arrays.fill(STAGE_SUM, 0.0);
            java.util.Arrays.fill(STAGE_MAX, 0.0);
            java.util.Arrays.fill(STAGE_COUNT, 0);
            stageWindowStart = now;
        }
    }

    private static void collect() {
        for (int i = 0; i < RING; i++) {
            if (!PENDING[i] || GL15.glGetQueryObjecti(END[i], GL15.GL_QUERY_RESULT_AVAILABLE) == 0) {
                continue;
            }
            PENDING[i] = false;
            double ms = (GL33.glGetQueryObjecti64(END[i], GL15.GL_QUERY_RESULT)
                    - GL33.glGetQueryObjecti64(START[i], GL15.GL_QUERY_RESULT)) / 1e6;
            if (ms >= 0 && ms < 1000) {
                sumMs += ms;
                maxMs = Math.max(maxMs, ms);
                count++;
            }
        }
        long now = System.nanoTime();
        if (now - windowStart > 1_000_000_000L && count > 0) {
            text = String.format(Locale.ROOT, "%.2f ms average, %.2f max (%d frames; sky stage to end of level, "
                    + "shares the GPU with the ray tracer)", sumMs / count, maxMs, count);
            sumMs = 0;
            maxMs = 0;
            count = 0;
            windowStart = now;
        }
    }
}
