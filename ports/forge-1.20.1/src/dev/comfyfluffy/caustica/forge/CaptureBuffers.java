package dev.comfyfluffy.caustica.forge;

import com.mojang.blaze3d.vertex.BufferBuilder;
import dev.comfyfluffy.caustica.legacy.VertexOutput;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;

import java.util.Map;

/**
 * Some mods draw block entities into the game's shared buffers (Minecraft.renderBuffers().bufferSource())
 * instead of the buffer source they are given, TaCZ's gun smith and ammo tables among them. While the ray
 * tracer captures one block entity, RenderBuffersMixin hands out this source, which feeds the capture, so those
 * models enter the scene (and nothing block-local leaks into the game's own batch). Render thread only.
 */
public final class CaptureBuffers {
    private static final Redirect REDIRECT = new Redirect();
    private static Thread owner;
    private static boolean taczRaised;

    private CaptureBuffers() {
    }

    public static void begin(MultiBufferSource target) {
        REDIRECT.target = target;
        owner = Thread.currentThread();
        DirectDraws.captureBegin();
        taczRaised = TaczStaticGuns.raise();
    }

    /** The capture itself (not the redirecting source), for DirectDraws. */
    static MultiBufferSource target() {
        return owner == Thread.currentThread() ? REDIRECT.target : null;
    }

    public static void end() {
        if (taczRaised) {
            TaczStaticGuns.lower();
            taczRaised = false;
        }
        REDIRECT.target = null;
        owner = null;
    }

    /** The capture's source while one is running on this thread, else null. */
    public static MultiBufferSource.BufferSource active() {
        return owner == Thread.currentThread() && REDIRECT.target != null ? REDIRECT : null;
    }

    /** True while the first-person hands are captured (FirstPersonHands). */
    static boolean hands;
    /** Set once per hand capture: TaCZ aims down the sights (its reticle lines up with the lens). */
    static boolean aimed;

    /**
     * TaCZ draws a sight's lens in two steps the ray tracer cannot copy: an invisible mask (colour writes off, only
     * the stencil) and then the reticle, clipped by the stencil to that mask. Captured as plain geometry the mask
     * is an opaque dark pane and the reticle shows outside the lens. So while the hands are captured, the mask is
     * left out (the lens is see-through), and the stencil-clipped reticle too, except when aiming down the sights,
     * where it lines up with the lens anyway.
     */
    private static boolean maskOnly() {
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            java.nio.ByteBuffer mask = stack.malloc(4);
            org.lwjgl.opengl.GL11.glGetBooleanv(org.lwjgl.opengl.GL11.GL_COLOR_WRITEMASK, mask);
            if (mask.get(0) == 0 && mask.get(1) == 0 && mask.get(2) == 0) {
                return true;
            }
        }
        return !aimed && org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_STENCIL_TEST)
                && org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_STENCIL_FUNC) != org.lwjgl.opengl.GL11.GL_ALWAYS;
    }

    private static final VertexOutput DROP = new VertexOutput() {
        public VertexOutput addVertex(float x, float y, float z) { return this; }
        public VertexOutput setColor(int r, int g, int b, int a) { return this; }
        public VertexOutput setUv(float u, float v) { return this; }
        public VertexOutput setUv1(int u, int v) { return this; }
        public VertexOutput setUv2(int u, int v) { return this; }
        public VertexOutput setNormal(float x, float y, float z) { return this; }
        @Override
        public void addVertex(float x, float y, float z, int argb, float u, float v, int overlay, int light,
                              float nx, float ny, float nz) {
        }
    };

    private static final class Redirect extends MultiBufferSource.BufferSource {
        private MultiBufferSource target;

        Redirect() {
            super(new BufferBuilder(256), Map.of());
        }

        @Override
        public VertexOutput getBuffer(RenderType type) {
            if (hands && maskOnly()) {
                return DROP;
            }
            return (VertexOutput) target.getBuffer(type);
        }

        @Override
        public void endLastBatch() {
        }

        @Override
        public void endBatch() {
        }

        @Override
        public void endBatch(RenderType type) {
        }
    }
}
