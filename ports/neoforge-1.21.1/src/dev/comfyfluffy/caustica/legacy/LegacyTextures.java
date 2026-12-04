package dev.comfyfluffy.caustica.legacy;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import dev.comfyfluffy.caustica.CausticaMod;
import dev.comfyfluffy.caustica.mixin.AbstractTextureAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

/**
 * Finds the game's OpenGL textures. Render thread only.
 *
 * <p>After a resource reload an atlas can keep its number and its size while everything in it has moved. All
 * known textures are therefore dropped when a reload starts, and the block atlas is only handed out again when the
 * new models are complete.
 */
public final class LegacyTextures {
    private static final ResourceLocation CELESTIALS = ResourceLocation.fromNamespaceAndPath("caustica", "celestials");
    private static final ResourceLocation SUN = ResourceLocation.withDefaultNamespace("textures/environment/sun.png");
    private static final ResourceLocation MOON = ResourceLocation.withDefaultNamespace("textures/environment/moon_phases.png");
    private static final int MOON_COLUMNS = 4;
    private static final int MOON_ROWS = 2;

    private record Known(AbstractTexture owner, GpuTextureView view) {
    }

    private static final Map<ResourceLocation, Known> KNOWN = new HashMap<>();
    /** The first models are still being loaded when the game starts. */
    private static boolean reloading = true;
    private static boolean celestialsFailed;
    private static boolean celestialsReady;
    private static float[] sunUv = {0f, 0f, 1f, 1f};
    private static int atlasWidth;
    private static int atlasHeight;
    private static int sunHeight;
    private static int moonWidth;
    private static int moonHeight;

    private LegacyTextures() {
    }

    public static void reloadStarted() {
        reloading = true;
        LegacyGame.resourcesReloading();
        KNOWN.values().forEach(known -> known.view.texture().close());
        KNOWN.clear();
        celestialsReady = false;
        celestialsFailed = false;
    }

    /** Returns true if a reload was running whose start was never announced. */
    public static boolean modelsCompleted() {
        boolean unannounced = !reloading;
        if (unannounced) {
            reloadStarted();
        }
        reloading = false;
        return unannounced;
    }

    /** Null while it cannot be used; ask again later. */
    public static GpuTextureView view(ResourceLocation location) {
        if (reloading && location.equals(TextureAtlas.LOCATION_BLOCKS)) {
            return null;
        }
        AbstractTexture owner = Minecraft.getInstance().getTextureManager().getTexture(location);
        int id = owner.getId();
        int previous = GlStateManager._getInteger(GL11.GL_TEXTURE_BINDING_2D);
        int width;
        int height;
        int mips;
        GlStateManager._bindTexture(id);
        try {
            width = level(0, GL11.GL_TEXTURE_WIDTH);
            height = level(0, GL11.GL_TEXTURE_HEIGHT);
            mips = 1;
            int last = GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL);
            while (mips <= last && (width >> mips > 0 || height >> mips > 0)
                    && level(mips, GL11.GL_TEXTURE_WIDTH) == Math.max(1, width >> mips)
                    && level(mips, GL11.GL_TEXTURE_HEIGHT) == Math.max(1, height >> mips)) {
                mips++;
            }
        } finally {
            GlStateManager._bindTexture(previous);
        }
        Known known = KNOWN.get(location);
        if (known != null) {
            GpuTexture old = known.view.texture();
            if (known.owner == owner && old.glId == id && old.width == width && old.height == height && old.mips == mips
                    && !old.isClosed()) {
                return known.view;
            }
            old.close();
            KNOWN.remove(location);
        }
        if (width <= 0 || height <= 0) {
            return null; // not uploaded yet
        }
        GpuTexture texture = new GpuTexture(location.toString(), id, width, height, mips,
                () -> ((AbstractTextureAccessor) owner).caustica$id() != id);
        GpuTextureView view = new GpuTextureView(texture);
        KNOWN.put(location, new Known(owner, view));
        return view;
    }

    private static int level(int level, int what) {
        return GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, level, what);
    }

    /** Sun on top, moon phases below: the shaders expect both in one texture. Null if they cannot be loaded. */
    public static GpuTextureView celestials() {
        if (reloading || celestialsFailed) {
            return null;
        }
        if (!celestialsReady) {
            try (NativeImage sun = load(SUN); NativeImage moon = load(MOON)) {
                NativeImage both = new NativeImage(Math.max(sun.getWidth(), moon.getWidth()), sun.getHeight() + moon.getHeight(), true);
                copy(sun, both, 0);
                copy(moon, both, sun.getHeight());
                atlasWidth = both.getWidth();
                atlasHeight = both.getHeight();
                sunHeight = sun.getHeight();
                moonWidth = moon.getWidth();
                moonHeight = moon.getHeight();
                sunUv = new float[]{0f, 0f, (float) sun.getWidth() / atlasWidth, (float) sunHeight / atlasHeight};
                Minecraft.getInstance().getTextureManager().register(CELESTIALS, new DynamicTexture(both)); // takes over the image
                celestialsReady = true;
            } catch (Exception e) {
                celestialsFailed = true;
                CausticaMod.LOGGER.warn("The sun and moon textures cannot be loaded", e);
                return null;
            }
        }
        return view(CELESTIALS);
    }

    private static NativeImage load(ResourceLocation location) throws Exception {
        try (InputStream in = Minecraft.getInstance().getResourceManager().open(location)) {
            return NativeImage.read(in);
        }
    }

    private static void copy(NativeImage from, NativeImage to, int top) {
        for (int y = 0; y < from.getHeight(); y++) {
            for (int x = 0; x < from.getWidth(); x++) {
                to.setPixelRGBA(x, top + y, from.getPixelRGBA(x, y)); // same channel order on both sides
            }
        }
    }

    public static float[] sunUv() {
        return sunUv;
    }

    /** Phases go from left to right, four per row. */
    public static float[] moonUv(int phase) {
        if (!celestialsReady) {
            return new float[]{0f, 0f, 1f, 1f};
        }
        int column = phase % MOON_COLUMNS;
        int row = phase / MOON_COLUMNS % MOON_ROWS;
        float cellU = (float) moonWidth / MOON_COLUMNS / atlasWidth;
        float cellV = (float) moonHeight / MOON_ROWS / atlasHeight;
        float top = (float) sunHeight / atlasHeight;
        return new float[]{column * cellU, top + row * cellV, (column + 1) * cellU, top + (row + 1) * cellV};
    }
}
