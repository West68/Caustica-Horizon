package dev.comfyfluffy.caustica.forge;

/**
 * The game's own OpenGL terrain is drawn and then covered by the ray traced picture; only its depth was used (the
 * GL fallback and the block outline), and both now take the traced depth instead (GlFallback.tracedDepth). So
 * while the ray tracer draws the world, the terrain is not drawn by OpenGL (GlTerrainSkipMixin). Switched in the
 * settings, effective at once.
 */
public final class GlTerrain {
    /** True: the game's OpenGL terrain is skipped while tracing. */
    static volatile boolean skipWhileTracing = true;

    private GlTerrain() {
    }

    public static boolean skip() {
        return skipWhileTracing && ExtVkBridge.tracing();
    }
}
