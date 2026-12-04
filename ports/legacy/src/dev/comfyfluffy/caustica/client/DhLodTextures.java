package dev.comfyfluffy.caustica.client;

import dev.comfyfluffy.caustica.CausticaMod;
import dev.comfyfluffy.caustica.rt.RtComposite;
import dev.comfyfluffy.caustica.rt.entity.RtEntityTextures;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

import java.lang.reflect.Method;

/**
 * Distant Horizons' block colour-ratio atlas, the texture its LOD faces refer to by tile. Here it is an OpenGL
 * texture owned by DH; it is registered with the game under a name of its own (without taking ownership), so the
 * ray tracer mirrors it like any game texture, new tiles included (the mirror is refreshed every few seconds).
 * Slot 0 (flat LOD colours) while it does not exist or cannot be read. Render thread only.
 */
public final class DhLodTextures {
    private static final ResourceLocation NAME = ResourceLocation.tryParse("caustica:dh_block_ratios");
    private static boolean unavailable;
    private static Object atlas;
    private static Method textureId;
    private static Shared shared;
    private static long frame = -1;
    private static int slot;

    /** Never loads, never frees: the texture belongs to Distant Horizons. */
    private static final class Shared extends AbstractTexture {
        void point(int glId) {
            id = glId;
        }

        @Override
        public void load(ResourceManager manager) {
        }

        @Override
        public void releaseId() {
            id = -1;
        }

        @Override
        public void close() {
            id = -1;
        }
    }

    private DhLodTextures() {
    }

    public static int slot() {
        long now = RtComposite.frameCounter();
        if (now == frame) {
            return slot;
        }
        frame = now;
        slot = 0;
        if (unavailable) {
            return 0;
        }
        try {
            if (atlas == null) {
                Class<?> c = Class.forName("com.seibel.distanthorizons.common.render.openGl.terrain.GlBlockTextureAtlas");
                atlas = c.getField("INSTANCE").get(null);
                textureId = c.getMethod("getTextureId");
            }
            int id = (int) textureId.invoke(atlas);
            if (id <= 0) {
                return 0;
            }
            if (shared == null) {
                shared = new Shared();
                shared.point(id);
                Minecraft.getInstance().getTextureManager().register(NAME, shared);
                CausticaMod.LOGGER.info("[Caustica RT] Distant Horizons block atlas shared with the ray tracer (texture {})", id);
            }
            shared.point(id); // DH makes a new texture when the atlas grows
            slot = RtEntityTextures.INSTANCE.slotFor(NAME);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            unavailable = true;
            CausticaMod.LOGGER.warn("[Caustica RT] Distant Horizons block atlas unavailable; LODs keep flat colours", e);
        }
        return slot;
    }
}
