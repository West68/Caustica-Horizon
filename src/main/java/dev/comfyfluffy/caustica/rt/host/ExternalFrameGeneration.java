package dev.comfyfluffy.caustica.rt.host;

import dev.comfyfluffy.caustica.extvk.ExtVkCore;
import dev.comfyfluffy.caustica.extvk.ExtVkPresenter;
import dev.comfyfluffy.caustica.ngx.NgxLibrary;
import dev.comfyfluffy.caustica.ngx.NgxRuntime;
import dev.comfyfluffy.caustica.rt.RtComposite;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * DLSS frame generation for the external device's own presenter, through NGX directly (Streamline needs the
 * game's swapchain). Inputs and constants are those of the tested Streamline path in render space: images
 * bottom row first, depth reversed, motion in pixels with the camera translation included.
 */
public final class ExternalFrameGeneration implements ExtVkPresenter.Generator {
    private final ExtVkCore core;
    private final long[] inputs = new long[7];
    private final Matrix4f clipToPrev = new Matrix4f();
    private final Matrix4f prevToClip = new Matrix4f();
    private NgxLibrary lib;
    private MemorySegment feature = MemorySegment.NULL;
    private boolean probed;
    private boolean available;
    private int limit;
    private int featureWidth = -1;
    private int featureHeight = -1;
    private int featureRenderWidth = -1;
    private int featureRenderHeight = -1;
    private boolean withHudless = true;
    private boolean mfgRefused;
    private long evaluations;
    private String state = "waiting for the first traced frame";

    public ExternalFrameGeneration(ExtVkCore core) {
        this.core = core;
    }

    @Override
    public int driverLimit() {
        return probed ? effectiveLimit() : 0;
    }

    /** Generated frames per rendered one: what the driver reports, or 3 with the MFG files (as in 26.2). */
    private int effectiveLimit() {
        return ExternalMfg.loaded() && !mfgRefused ? Math.max(3, limit) : Math.max(1, limit);
    }

    @Override
    public String status() {
        return state;
    }

    @Override
    public int record(VkCommandBuffer cmd, ExtVkPresenter.Inputs in) {
        if (!RtComposite.INSTANCE.externalFgInputs(inputs, clipToPrev, prevToClip)) {
            state = "no traced picture this frame (menus and loading are normal)";
            return 0;
        }
        if (lib == null) {
            lib = NgxRuntime.INSTANCE.acquire(core.vk());
            if (lib == null) {
                throw new IllegalStateException("NGX is not available (see the game log)");
            }
        }
        if (!probed) {
            if (!lib.hasDlssg()) {
                throw new IllegalStateException("the bundled NGX shim has no DLSS frame generation");
            }
            probed = true;
            available = lib.dlssgAvailable();
            limit = lib.dlssgMultiFrameCountMax();
        }
        if (!available) {
            throw new IllegalStateException("DLSS frame generation is not available on this GPU or driver");
        }
        int renderWidth = (int) inputs[4];
        int renderHeight = (int) inputs[5];
        boolean reset = inputs[6] != 0 || in.reset; // in.reset: frame generation was just switched on or changed
        if (feature.equals(MemorySegment.NULL) || featureWidth != in.width || featureHeight != in.height
                || featureRenderWidth != renderWidth || featureRenderHeight != renderHeight) {
            releaseFeature();
            int w = in.width;
            int h = in.height;
            MemorySegment[] made = new MemorySegment[1];
            in.runNow.accept(c -> made[0] = lib.createDlssg(c.address(), w, h, renderWidth, renderHeight, in.format));
            if (made[0] == null || made[0].equals(MemorySegment.NULL)) {
                throw new IllegalStateException("creating DLSS frame generation failed: 0x" + Integer.toHexString(lib.lastResult()));
            }
            feature = made[0];
            featureWidth = w;
            featureHeight = h;
            featureRenderWidth = renderWidth;
            featureRenderHeight = renderHeight;
            reset = true;
        }
        int count = Math.max(1, Math.min(in.count, effectiveLimit()));
        for (int index = 1; index <= count; index++) {
            int rc = evaluate(cmd, in, count, index, renderWidth, renderHeight, reset, withHudless && in.hudlessView != 0L);
            if (NgxRuntime.ngxFailed(rc) && withHudless && in.hudlessView != 0L) {
                // Some drivers refuse the interface hint; without it the interface may smear, but frames still come.
                withHudless = false;
                rc = evaluate(cmd, in, count, index, renderWidth, renderHeight, reset, false);
            }
            if (NgxRuntime.ngxFailed(rc) && count > Math.max(1, limit) && !mfgRefused) {
                // More frames than the driver reports were refused: stay at the driver's count from now on.
                mfgRefused = true;
                state = "3x/4x refused (0x" + Integer.toHexString(rc) + "); using the driver's " + (Math.max(1, limit) + 1) + "x";
                return 0;
            }
            if (NgxRuntime.ngxFailed(rc)) {
                throw new IllegalStateException("DLSS frame generation failed: 0x" + Integer.toHexString(rc)
                        + " last=0x" + Integer.toHexString(lib.lastResult()));
            }
            if (index < count) {
                barrier(cmd);
            }
        }
        evaluations++;
        state = "running, " + (count + 1) + "x (driver reports " + (Math.max(1, limit) + 1) + "x"
                + (ExternalMfg.loaded() ? ", MFG unlocks 4x" : "") + "), " + featureWidth + "x"
                + featureHeight + " from " + renderWidth + "x" + renderHeight + ", " + evaluations + " frames"
                + (withHudless ? "" : ", interface hint refused by the driver");
        return count;
    }

    private int evaluate(VkCommandBuffer cmd, ExtVkPresenter.Inputs in, int count, int index, int renderWidth,
                         int renderHeight, boolean reset, boolean hudless) {
        try (Arena arena = Arena.ofConfined()) {
            return lib.evaluateDlssg(cmd.address(), feature,
                    in.colorView, in.colorImage, in.format,
                    inputs[0], inputs[1], VK10.VK_FORMAT_R32_SFLOAT,
                    inputs[2], inputs[3], VK10.VK_FORMAT_R16G16_SFLOAT,
                    hudless ? in.hudlessView : 0L, hudless ? in.hudlessImage : 0L, hudless ? in.format : 0,
                    0L, 0L, 0,
                    in.outputViews[index - 1], in.outputImages[index - 1], in.format,
                    0L, 0L, 0,
                    in.width, in.height, renderWidth, renderHeight, count, index,
                    1.0f / Math.max(1, renderWidth), 1.0f / Math.max(1, renderHeight),
                    1, 0, 1, reset && index == 1 ? 1 : 0,
                    MemorySegment.NULL, MemorySegment.NULL, matrix(arena, clipToPrev), matrix(arena, prevToClip));
        }
    }

    private static void barrier(VkCommandBuffer cmd) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType$Default().srcAccessMask(VK10.VK_ACCESS_MEMORY_WRITE_BIT)
                    .dstAccessMask(VK10.VK_ACCESS_MEMORY_READ_BIT | VK10.VK_ACCESS_MEMORY_WRITE_BIT);
            VK10.vkCmdPipelineBarrier(cmd, VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                    0, barrier, null, null);
        }
    }

    /** NGX takes row-major matrices. */
    private static MemorySegment matrix(Arena arena, Matrix4fc m) {
        MemorySegment segment = arena.allocate(ValueLayout.JAVA_FLOAT, 16);
        float[] values = {m.m00(), m.m01(), m.m02(), m.m03(), m.m10(), m.m11(), m.m12(), m.m13(),
                m.m20(), m.m21(), m.m22(), m.m23(), m.m30(), m.m31(), m.m32(), m.m33()};
        for (int i = 0; i < 16; i++) {
            segment.setAtIndex(ValueLayout.JAVA_FLOAT, i, values[i]);
        }
        return segment;
    }

    private void releaseFeature() {
        if (lib != null && !feature.equals(MemorySegment.NULL)) {
            // The feature is only used on the main queue; the present queue keeps running.
            synchronized (core.queueLock()) {
                VK10.vkQueueWaitIdle(core.graphicsQueue());
            }
            lib.release(feature);
        }
        feature = MemorySegment.NULL;
        featureWidth = featureHeight = featureRenderWidth = featureRenderHeight = -1;
    }

    @Override
    public void release() {
        if (lib != null && !feature.equals(MemorySegment.NULL)) {
            lib.release(feature);
        }
        feature = MemorySegment.NULL;
    }
}
