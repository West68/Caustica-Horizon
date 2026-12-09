package dev.comfyfluffy.caustica.client;

//? if <26.4 {
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.opengl.FrameBufferCache;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.textures.GpuTexture;
//?}
import com.mojang.blaze3d.textures.GpuTextureView;
//? if <26.4 {
import dev.comfyfluffy.caustica.rt.host.RtHosts;

import java.util.HashMap;
import java.util.Map;
//?}

/**
 * The external Vulkan device's copy of the traced depth (RGBA16F, depth in alpha, bottom row first), seen as a
 * texture of the game's OpenGL renderer, so schematics and overlays can be hidden behind the traced world.
 * Only valid after {@link RtHosts#finishFrame}, which makes OpenGL wait for the copy.
 */
final class SharedDepthTexture {
    //? if <26.4 {
    /** One wrapper per frame slot; the slots take turns. */
    private static final Map<Integer, View> VIEWS = new HashMap<>();
    /** Never used for framebuffers: the texture is only sampled. */
    private static final FrameBufferCache NO_FRAMEBUFFERS = new FrameBufferCache();

    private SharedDepthTexture() {
    }

    /** This frame's depth, or null when there is none (yet). */
    static GpuTextureView current() {
        int[] depth = RtHosts.sharedDepth();
        if (depth == null) {
            return null;
        }
        View view = VIEWS.get(depth[0]);
        if (view != null && (view.texture().getWidth(0) != depth[1] || view.texture().getHeight(0) != depth[2])) {
            release(); // resized: every slot made a new picture, and the old names may be reused
            view = null;
        }
        if (view == null) {
            view = new View(new Texture(depth[0], depth[1], depth[2], NO_FRAMEBUFFERS), NO_FRAMEBUFFERS);
            VIEWS.put(depth[0], view);
        }
        return view;
    }

    static void release() {
        for (View view : VIEWS.values()) {
            view.close(); // the texture is not closed, so this never deletes it
        }
        VIEWS.clear();
    }

    private static final class Texture extends GlTexture {
        Texture(int id, int width, int height, FrameBufferCache cache) {
            super(GpuTexture.USAGE_TEXTURE_BINDING, "Caustica shared RT depth", GpuFormat.RGBA16_FLOAT, width, height, 1, 1, id, cache);
        }

        @Override
        public void close() {
            closed = true; // the external Vulkan device owns the texture; deleting it here would break the next frame
        }
    }

    private static final class View extends GlTextureView {
        View(Texture texture, FrameBufferCache cache) {
            super(texture, 0, 1, cache);
        }
    }
    //?} else {
    /*private SharedDepthTexture() {
    }

    static GpuTextureView current() {
        return null;
    }

    static void release() {
    }
    *///?}
}
