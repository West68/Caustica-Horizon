package dev.comfyfluffy.caustica.forge;

import dev.comfyfluffy.caustica.CausticaMod;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;

import java.util.Locale;

/**
 * GPU time of the game's own OpenGL world (from the sky stage to the end of the level, before the ray traced
 * picture replaces it), shown in the external Vulkan status. Timestamps are read once available, never waited
 * for. The GPU also runs the ray tracer at the same time, so this is an upper bound. Diagnostics only.
 */
final class GlWorldTimer {
    private static final int RING = 8;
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
        if (!open || failed) {
            return;
        }
        open = false;
        GL33.glQueryCounter(END[slot], GL33.GL_TIMESTAMP);
        PENDING[slot] = true;
        slot = (slot + 1) % RING;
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
