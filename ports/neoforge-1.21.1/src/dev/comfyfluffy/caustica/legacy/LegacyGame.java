package dev.comfyfluffy.caustica.legacy;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import dev.comfyfluffy.caustica.mixin.ClientLevelAccessor;
import dev.comfyfluffy.caustica.mixin.LevelRendererAccessor;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.server.level.BlockDestructionProgress;

import java.util.SortedSet;
import java.util.concurrent.ConcurrentHashMap;

/** Small differences between the game versions. */
public final class LegacyGame {
    private record SpriteInfo(boolean opaque, IntList frames) {
    }

    /** By identity: {@link SpriteContents} does not override equals. Cleared on every resource reload. */
    private static final ConcurrentHashMap<SpriteContents, SpriteInfo> SPRITES = new ConcurrentHashMap<>();

    private LegacyGame() {
    }

    static void resourcesReloading() {
        SPRITES.clear();
    }

    // ---- Images and sprites; also used by the meshing threads ----

    /** Despite its name, getPixelRGBA returns ABGR. */
    public static int pixelArgb(NativeImage image, int x, int y) {
        return ARGB.fromAbgr(image.getPixelRGBA(x, y));
    }

    public static NativeImage image(SpriteContents contents) {
        return contents.getOriginalImage();
    }

    private static SpriteInfo info(SpriteContents contents) {
        return SPRITES.computeIfAbsent(contents, c -> {
            NativeImage image = c.getOriginalImage();
            boolean opaque = true;
            for (int y = 0; opaque && y < image.getHeight(); y++) {
                for (int x = 0; opaque && x < image.getWidth(); x++) {
                    opaque = image.getPixelRGBA(x, y) >>> 24 == 255;
                }
            }
            return new SpriteInfo(opaque, new IntArrayList(c.getUniqueFrames().toArray()));
        });
    }

    /** No pixel of any frame is transparent. */
    public static boolean opaque(SpriteContents contents) {
        return info(contents).opaque;
    }

    /** More than one different frame. Sprites without an animation report a single frame. */
    public static boolean animated(SpriteContents contents) {
        return info(contents).frames.size() > 1;
    }

    public static IntList frames(SpriteContents contents) {
        return info(contents).frames;
    }

    // ---- World ----

    /** Radians: 0 when the sun is highest, growing towards sunset. */
    public static float sunAngle(ClientLevel level, float partial) {
        return level == null ? 0f : level.getSunAngle(partial);
    }

    /** 0 is the full moon, 4 the new moon. */
    public static float moonPhase(ClientLevel level) {
        return level == null ? 0f : level.getMoonPhase();
    }

    public static float starBrightness(ClientLevel level, float partial) {
        return level == null ? 0f : level.getStarBrightness(partial) * (1f - level.getRainLevel(partial));
    }

    public static int skyFlashTime(ClientLevel level) {
        return ((ClientLevelAccessor) level).caustica$skyFlashTime();
    }

    public static Long2ObjectMap<SortedSet<BlockDestructionProgress>> destructionProgress() {
        return ((LevelRendererAccessor) Minecraft.getInstance().levelRenderer).caustica$destructionProgress();
    }

    /** Only asked for by frame generation, which is off. */
    public static GpuTexture colorTexture(RenderTarget target) {
        return null;
    }
}
