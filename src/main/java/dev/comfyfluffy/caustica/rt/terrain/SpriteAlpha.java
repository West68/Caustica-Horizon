package dev.comfyfluffy.caustica.rt.terrain;

import dev.comfyfluffy.caustica.mixin.SpriteContentsAccessor;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.renderer.texture.SpriteContents;

/**
 * Tells cutout textures from translucent ones by their pixels. The game calls a sprite translucent as soon as one
 * pixel is neither 0 nor 255, so a few stray alpha-2 pixels in a resource pack's plant put the whole face into the
 * translucent bucket, which has no alpha test: the holes were drawn solid, in the filler colour behind them.
 */
final class SpriteAlpha {
    /** Alpha this close to either end is invisible/solid to the eye: authoring or compression noise. */
    static final int NOISE = 3;

    private static final ConcurrentHashMap<SpriteContents, Boolean> CUTOUT = new ConcurrentHashMap<>();

    static void clearCache() {
        CUTOUT.clear();
    }

    /** Has holes, and every pixel of every frame is a hole or solid. */
    static boolean cutout(SpriteContents contents) {
        return CUTOUT.computeIfAbsent(contents, c -> {
            var image = ((SpriteContentsAccessor) c).caustica$originalImage();
            int width = image.getWidth();
            int[] alpha = new int[width * image.getHeight()];
            for (int i = 0; i < alpha.length; i++) alpha[i] = image.getPixel(i % width, i / width) >>> 24;
            return cutout(alpha);
        });
    }

    static boolean cutout(int[] alpha) {
        boolean hole = false;
        for (int a : alpha) {
            if (a > NOISE && a < 255 - NOISE) return false; // real partial transparency
            hole |= a <= NOISE;
        }
        return hole;
    }

    private SpriteAlpha() {}
}
