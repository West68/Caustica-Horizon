package dev.comfyfluffy.caustica.rt.host;

//? if <26.4 {
import com.mojang.blaze3d.opengl.GlTexture;
//?}
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import dev.comfyfluffy.caustica.CausticaMod;
import dev.comfyfluffy.caustica.extvk.ExtVk;
import dev.comfyfluffy.caustica.extvk.ExtVkCore;
import dev.comfyfluffy.caustica.extvk.ExtVkMonitor;
import dev.comfyfluffy.caustica.extvk.ExtVkMonitor.Module;
import dev.comfyfluffy.caustica.mixin.GpuDeviceAccessor;
import dev.comfyfluffy.caustica.rt.EnhancedGpuTimings;
import dev.comfyfluffy.caustica.rt.RtContext;
import dev.comfyfluffy.caustica.rt.RtDebugLabels;
import dev.comfyfluffy.caustica.rt.RtDeviceBringup;
import dev.comfyfluffy.caustica.rt.RtMemoryResidency;
import dev.comfyfluffy.caustica.rt.VulkanDiagnostics;
import dev.comfyfluffy.caustica.rt.entity.RtEntities;
import dev.comfyfluffy.caustica.rt.pipeline.RtDlssRr;
import dev.comfyfluffy.caustica.rt.terrain.RtTerrain;
import dev.comfyfluffy.caustica.streamline.StreamlineRuntime;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaBudget;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.Locale;

/**
 * Picks the {@link RtHost} and carries the external device's hooks. All methods do nothing (or return the neutral
 * answer) on Minecraft's own device, so callers need no checks and that path behaves as it always did.
 */
public final class RtHosts {
    private static MinecraftRtHost minecraft;
    private static ExternalRtHost external;
    private static boolean newTick;

    private RtHosts() {
    }

    /** The current host, or null when there is no Vulkan device (or the external one has failed). */
    public static RtHost current() {
        if (ExtVk.core() != null) {
            return ExtVk.fullFailed() ? null : external;
        }
        if (!(((GpuDeviceAccessor) RenderSystem.getDevice()).caustica$getBackend() instanceof VulkanDevice device)) {
            return null;
        }
        if (minecraft == null || minecraft.minecraftDevice() != device) {
            minecraft = new MinecraftRtHost(device);
        }
        return minecraft;
    }

    /** The external device exists and works. False after a failure and after shutdown. */
    private static boolean live() {
        return external != null && ExtVk.core() != null && !failed();
    }

    /** True for the whole session once the full renderer was started on the external device. */
    public static boolean external() {
        return ExtVk.core() != null;
    }

    /** The external device has failed; the renderer must stay off until the next launch. */
    public static boolean failed() {
        return ExtVk.fullFailed();
    }

    /** Whether the user switched this module off in caustica-extvk.properties. */
    public static boolean off(String module) {
        return ExtVk.disabled(module);
    }

    /** Called once after {@link ExtVk#start}; connects the renderer if the external device came up. */
    public static void connect() {
        ExtVkCore core = ExtVk.core();
        if (core == null) {
            return;
        }
        try {
            if (!RenderSystem.getDevice().getDeviceInfo().isZZeroToOne()) {
                throw new IllegalStateException("the OpenGL driver lacks GL_ARB_clip_control, so depth values would be wrong");
            }
            if (StreamlineRuntime.initialized()) {
                // Started while Minecraft probed Vulkan. It belongs to a swapchain that does not exist here, and
                // would make DLSS take the wrong path.
                CausticaMod.LOGGER.info("[external Vulkan] shutting down Streamline; DLSS uses NGX directly");
                StreamlineRuntime.shutdown();
            }
            external = new ExternalRtHost(core);
            ExtVkCore.Features f = core.features();
            RtMemoryResidency.configureExternal(f.memoryBudget());
            VulkanDiagnostics.configureExternal(f.deviceFault());
            RtDeviceBringup.configureExternal(core.vk(), f.invocationReorder(), f.opacityMicromaps(), f.wideLines(),
                    f.maxLineWidth(), f.overlaySamples(), core.computeFamily(), f.vendorId(), f.driverVersion(), f.deviceName());
            if (!RtDeviceBringup.rtRequested()) {
                throw new IllegalStateException("ray tracing is switched off in Caustica's settings (or by K); switch it on and restart");
            }
            addGauges(ExtVk.monitor());
            if (ExtVk.presenter() != null) {
                ExtVk.presenter().setGenerator(new ExternalFrameGeneration(core));
            }
            for (String[] pair : new String[][]{{"entities", "ENTITIES"}, {"dlss", "DLSS"}, {"overlay", "OVERLAY"}, {"cache", "CACHE"}}) {
                if (off(pair[0])) {
                    ExtVk.monitor().off(Module.valueOf(pair[1]), "switched off in caustica-extvk.properties");
                }
            }
        } catch (Throwable t) {
            ExtVk.failFull("connecting the renderer failed", t);
        }
    }

    private static void addGauges(ExtVkMonitor monitor) {
        monitor.gauge("gpu milliseconds", () -> {
            String[] names = {"scene", "trace", "dlss/upscale", "exposure", "display", "copy", "total"};
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < names.length; i++) {
                double ms = EnhancedGpuTimings.latestSpanMs(i);
                out.append(i == 0 ? "" : ", ").append(names[i]).append(' ').append(ms < 0 ? "n/a" : String.format(Locale.ROOT, "%.2f", ms));
            }
            return out.toString();
        });
        monitor.gauge("terrain", () -> RtTerrain.currentOrNull() == null ? "not created yet"
                : RtTerrain.memoryStats() + ", lights " + RtTerrain.currentOrNull().lightCount()
                + ", ready revision " + RtTerrain.currentOrNull().readyRevision());
        monitor.gauge("entities", () -> "enabled=" + RtEntities.enabled());
        monitor.gauge("dlss", () -> "enabled=" + RtDlssRr.enabled() + ", ready=" + RtDlssRr.INSTANCE.isReady()
                + ", size " + RtDlssRr.INSTANCE.featureSizeSummary());
        monitor.gauge("video memory", RtHosts::videoMemory);
        monitor.gauge("overlay depth", () -> depthFailed ? "failed, overlays unoccluded"
                : depthFills + " frames with traced depth, " + depthMisses + " without");
    }

    private static String videoMemory() {
        RtContext ctx = RtContext.currentOrNull();
        if (ctx == null) {
            return "no renderer yet";
        }
        StringBuilder out = new StringBuilder();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VmaBudget.Buffer budgets = VmaBudget.calloc(VK10.VK_MAX_MEMORY_HEAPS, stack);
            Vma.vmaGetHeapBudgets(ctx.vma(), budgets);
            for (int i = 0; i < 2; i++) {
                out.append(i == 0 ? "" : "; ").append(String.format(Locale.ROOT,
                        "heap %d: game uses %d of %d MiB, renderer allocated %d MiB", i, budgets.get(i).usage() >> 20,
                        budgets.get(i).budget() >> 20, budgets.get(i).statistics().allocationBytes() >> 20));
            }
        }
        return out.toString();
    }

    // ---- Textures ----

    /** Vulkan view of an OpenGL texture on the external device; 0 otherwise or when it cannot be shared. */
    public static long imageView(GpuTextureView view) {
        return live() ? external.imageView(view) : 0L;
    }

    /** Target for passes that draw over the finished picture; only valid inside an external frame. */
    public static long frameTargetView() {
        return external.core().targetView();
    }

    // ---- Shared depth ----

    private static long depthAskedFrame = -1;
    private static boolean depthFailed;

    /** OpenGL overlays want the traced depth; asked once per frame, so unused versions never pay for the copy. */
    public static void askForDepth() {
        if (live()) {
            depthAskedFrame = external.core().frames();
        }
    }

    /** Vulkan image to copy this frame's depth into, or 0 when nobody asked or it cannot be shared. */
    public static long frameDepthImage(int width, int height) {
        if (!live() || depthFailed || depthAskedFrame < external.core().frames() - 2) {
            return 0L;
        }
        try {
            return external.core().depthImage(width, height);
        } catch (Throwable t) {
            depthFailed = true; // overlays then draw unoccluded, as before; the picture itself is unaffected
            error(Module.HANDOFF, "sharing the depth with OpenGL failed; schematics and overlays draw unoccluded", t);
            return 0L;
        }
    }

    private static long depthFills, depthMisses;
    private static boolean depthFillLogged;

    /** Whether the overlay layer got the traced depth this frame; for the monitor. */
    public static void depthFilled(boolean filled) {
        if (!live()) {
            return;
        }
        if (filled) {
            depthFills++;
            if (!depthFillLogged) {
                depthFillLogged = true;
                CausticaMod.LOGGER.info("[external Vulkan] OpenGL overlays now test against the traced depth");
            }
        } else {
            depthMisses++;
        }
    }

    /** {name, width, height} of the depth shown with the last frame, or null. Read after {@link #finishFrame}. */
    public static int[] sharedDepth() {
        if (!live()) {
            return null;
        }
        ExtVkCore core = external.core();
        int id = core.depthTexture();
        return id == 0 ? null : new int[]{id, core.depthWidth(), core.depthHeight()};
    }

    // ---- Frame ----

    /** Once per client tick: animated textures may have changed. */
    public static void tick(boolean inWorld) {
        newTick = true;
        if (!inWorld) {
            ExtVk.fullIdle();
        }
    }

    /** About to do something a driver may crash on, before the first frame has started. */
    public static void riskyWork() {
        if (live()) {
            ExtVk.fullFrameStarting();
        }
    }

    /**
     * Submits and shows the external frame, if one is open. Runs last, after the world overlays. Never throws:
     * this sits in a finally block of the game's own frame.
     */
    public static void finishFrame(RenderTarget main) {
        if (!live() || !external.core().inFrame()) {
            return;
        }
        //? if <26.4 {
        try {
            if (!(main.getColorTexture() instanceof GlTexture texture)) {
                throw new IllegalStateException("the game's picture is not an OpenGL texture: " + main.getColorTexture());
            }
            boolean tick = newTick;
            newTick = false;
            external.core().endFrame(texture.glId(), main.width, main.height, tick, source -> ((GpuTexture) source).isClosed());
            ExtVk.fullFrameFinished();
        } catch (Throwable t) {
            fail("submitting or showing a frame failed", t);
        }
        //?}
    }

    /** For good: a partly submitted frame cannot be taken back. */
    public static void fail(String what, Throwable t) {
        ExtVk.failFull(what, t);
    }

    // ---- Monitoring ----

    private static ExtVkMonitor monitor() {
        return ExtVk.monitor();
    }

    /** Enters a named step; the module is derived from the name. */
    public static void step(String label) {
        ExtVkMonitor m = monitor();
        if (m != null) {
            m.step(ExtVkMonitor.classify(label), label);
        }
    }

    public static void step(Module module, String label) {
        ExtVkMonitor m = monitor();
        if (m != null) {
            m.step(module, label);
        }
    }

    public static void ok(Module module) {
        ExtVkMonitor m = monitor();
        if (m != null) {
            m.ok(module);
        }
    }

    public static void error(Module module, String what, Throwable t) {
        ExtVkMonitor m = monitor();
        if (m != null) {
            m.error(module, what, t);
        }
    }

    /** For exceptions caught far from their cause: blames the step that was running. */
    public static void errorInCurrentStep(String what, Throwable t) {
        ExtVkMonitor m = monitor();
        if (m != null) {
            m.error(m.current(), what, t);
        }
    }

    /** Why the world is still drawn by the game instead of the ray tracer. */
    public static void waiting(String reason) {
        ExtVkMonitor m = monitor();
        if (m != null) {
            m.waiting(Module.FRAME, reason);
        }
    }

    /**
     * A labelled group of GPU commands: a CPU step and, where the driver can do it, progress marks written by the
     * GPU. Only frame commands are marked; background builds run on other threads.
     */
    public static RtDebugLabels.Scope scope(VkCommandBuffer cmd, String label) {
        if (!live() || !RenderSystem.isOnRenderThread() || !external.core().inFrame()) {
            return RtDebugLabels.Scope.NOOP;
        }
        Module module = ExtVkMonitor.classify(label);
        step(module, label);
        ExtVkCore core = external.core();
        int mark = core.markBegin(cmd, label);
        return () -> {
            core.markEnd(cmd, mark);
            ok(module);
        };
    }
}
