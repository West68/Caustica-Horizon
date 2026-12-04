package dev.comfyfluffy.caustica.neoforge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.comfyfluffy.caustica.CausticaConfig;
import dev.comfyfluffy.caustica.CausticaMod;
import dev.comfyfluffy.caustica.extvk.ExtVk;
import dev.comfyfluffy.caustica.extvk.ExtVkMonitor;
import dev.comfyfluffy.caustica.legacy.LegacyTextures;
import dev.comfyfluffy.caustica.ngx.NgxRuntime;
import dev.comfyfluffy.caustica.rt.RtComposite;
import dev.comfyfluffy.caustica.rt.RtContext;
import dev.comfyfluffy.caustica.rt.RtDeviceBringup;
import dev.comfyfluffy.caustica.rt.entity.RtEntityTextures;
import dev.comfyfluffy.caustica.rt.host.RtHosts;
import dev.comfyfluffy.caustica.rt.material.RtBlockMaterials;
import dev.comfyfluffy.caustica.rt.terrain.RtTerrain;
import dev.comfyfluffy.caustica.rt.terrain.RtWorkerPool;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * Drives the full renderer in mode=caustica. Every entry point does nothing in the other modes, and loads none of
 * the renderer's classes there. Errors end the full renderer for this session; the game's own picture returns.
 */
public final class FullRenderer {
    /** OpenGL's depth of -1 (near) to 1 (far) becomes 1 (near) to 0 (far), which the renderer expects. */
    private static final Matrix4f REVERSE_DEPTH = new Matrix4f().m22(-0.5f).m32(0.5f);

    private static final Matrix4f PROJECTION = new Matrix4f();
    private static final Matrix4f ROTATION = new Matrix4f();
    private static boolean connected;
    private static boolean frameOpen;

    private FullRenderer() {
    }

    private static boolean running() {
        return connected && !ExtVk.fullFailed();
    }

    /** Right after {@link ExtVk#start}. */
    static void connect() {
        if (!ExtVk.fullStarted()) {
            return;
        }
        CausticaConfig.ensureRegistered();
        CausticaConfig.saveIfMissing();
        RtHosts.connect();
        connected = !ExtVk.fullFailed() && RtDeviceBringup.rtRequested();
        if (connected) {
            ExtVk.monitor().off(ExtVkMonitor.Module.OVERLAY, "block outlines and name tags are not ported to this version yet");
            watchFrameGeneration();
        }
    }

    // ---- Frame generation and Reflex ----
    // Caustica's own DLSS-G and Reflex need Minecraft's Vulkan swapchain, which this version does not have. The
    // traced picture is written into the game's picture before the hand, so a mod that generates frames from the
    // game's OpenGL picture (Super Resolution with Wisteria) provides both on top of it.

    private static final boolean SUPER_RESOLUTION = dev.comfyfluffy.caustica.legacy.FabricLoader.getInstance().isModLoaded("super_resolution");
    private static final boolean WISTERIA = dev.comfyfluffy.caustica.legacy.FabricLoader.getInstance().isModLoaded("wisteria");
    private static int lastTargetWidth, lastTargetHeight, lastWindowWidth, lastWindowHeight;
    private static String targetNote = "no frame yet";

    private static void watchFrameGeneration() {
        String provider = SUPER_RESOLUTION && WISTERIA ? "Super Resolution + Wisteria (DLSS frame generation and Reflex run there, on the traced picture)"
                : SUPER_RESOLUTION ? "Super Resolution without Wisteria: no multi frame generation"
                : "none: Caustica's own frame generation needs Minecraft's Vulkan; install Super Resolution and Wisteria";
        CausticaMod.LOGGER.info("[external Vulkan] frame generation and Reflex: {}", provider);
        ExtVk.monitor().gauge("frame generation", () -> provider);
        ExtVk.monitor().gauge("picture size", () -> targetNote);
    }

    /** Super Resolution may draw the world smaller than the window; the traced picture then loses detail twice. */
    private static void watchTargetSize(RenderTarget target) {
        var window = Minecraft.getInstance().getWindow();
        int ww = window.getWidth(), wh = window.getHeight();
        if (target.width == lastTargetWidth && target.height == lastTargetHeight && ww == lastWindowWidth && wh == lastWindowHeight) {
            return;
        }
        lastTargetWidth = target.width;
        lastTargetHeight = target.height;
        lastWindowWidth = ww;
        lastWindowHeight = wh;
        boolean smaller = target.width < ww || target.height < wh;
        targetNote = "game picture " + target.width + "x" + target.height + ", window " + ww + "x" + wh
                + (smaller ? " (smaller: set Super Resolution's render scale to 100% so DLSS ray reconstruction is not upscaled twice)" : "");
        if (smaller) {
            CausticaMod.LOGGER.warn("[external Vulkan] {}", targetNote);
        } else {
            CausticaMod.LOGGER.info("[external Vulkan] {}", targetNote);
        }
    }

    static void tick(boolean inWorld) {
        if (!running()) {
            return;
        }
        try {
            RtHosts.tick(inWorld);
            RtContext ctx = RtContext.get();
            if (ctx == null) {
                RtHosts.waiting("the renderer's Vulkan context could not be created, see latest.log");
                return;
            }
            RtComposite.INSTANCE.ensureResourcesReady(ctx); // materials first, the terrain needs them
            RtTerrain.update(ctx);
            if (inWorld && RtComposite.INSTANCE.hasFailed()) {
                RtHosts.waiting("the renderer has stopped after an error; F3+A tries again");
            } else if (inWorld && RtTerrain.currentOrNull() == null) {
                RtHosts.waiting("the first terrain is still being built");
            }
        } catch (Throwable t) {
            RtHosts.fail("the client tick failed", t);
        }
    }

    static void frameStart() {
        if (!running()) {
            return;
        }
        try {
            RtComposite.INSTANCE.beginFrame();
            frameOpen = true;
        } catch (Throwable t) {
            RtHosts.fail("starting the game frame failed", t);
        }
    }

    static void frameEnd() {
        if (!frameOpen) {
            return;
        }
        frameOpen = false;
        if (running()) {
            try {
                RtComposite.INSTANCE.endFrame();
            } catch (Throwable t) {
                RtHosts.fail("ending the game frame failed", t);
            }
        }
    }

    /** After the world, before the hand. Replaces the whole picture, also what the game drew as entities. */
    static void drawWorld(Matrix4fc projection, Matrix4fc rotation, double x, double y, double z, RenderTarget target) {
        if (!running() || !frameOpen) {
            return;
        }
        REVERSE_DEPTH.mul(projection, PROJECTION);
        if (!PROJECTION.isFinite() || !rotation.isFinite()) {
            return;
        }
        watchTargetSize(target);
        try {
            RtComposite.INSTANCE.captureFrame(PROJECTION, ROTATION.set(rotation), x, y, z);
            RtComposite.INSTANCE.composite(null, target.width, target.height);
        } catch (Throwable t) {
            RtHosts.fail("the renderer failed", t);
        }
        if (!running()) {
            return; // nothing may be submitted any more
        }
        try {
            RtComposite.INSTANCE.finishGraphicsUse();
        } catch (Throwable t) {
            RtHosts.fail("finishing the frame's GPU work failed", t);
            return;
        }
        RtHosts.finishFrame(target);
    }

    // ---- Called by mixins ----

    public static void blocksChanged(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        if (running()) {
            RtTerrain.markBlocksDirty(minX, minY, minZ, maxX, maxY, maxZ);
        }
    }

    public static void everythingChanged() {
        if (running()) {
            RtTerrain.requestFullClear();
            RtComposite.INSTANCE.resetFailureLatch();
        }
    }

    public static void reloadStarted() {
        if (!RenderSystem.isOnRenderThread()) {
            Minecraft.getInstance().execute(FullRenderer::reloadStarted);
            return;
        }
        if (running()) {
            try {
                RtComposite.INSTANCE.onResourceReloadStart();
            } catch (Throwable t) {
                RtHosts.fail("preparing for a resource reload failed", t);
            }
        }
        LegacyTextures.reloadStarted(); // in every mode, so that the bookkeeping is right when it is needed
    }

    static void modelsCompleted() {
        if (LegacyTextures.modelsCompleted() && running()) {
            CausticaMod.LOGGER.warn("[external Vulkan] models were reloaded without an announcement; rebuilding everything");
            try {
                RtComposite.INSTANCE.onResourceReloadStart();
            } catch (Throwable t) {
                RtHosts.fail("handling an unannounced resource reload failed", t);
            }
        }
    }

    /** Before {@link ExtVk#stop}: the renderer lives on its device. */
    static void shutdown() {
        if (!connected) {
            return;
        }
        connected = false;
        if (ExtVk.fullFailed() || !RenderSystem.isOnRenderThread()) {
            // The GPU may still be using everything, and waiting could hang. The driver frees it on exit.
            RtWorkerPool.INSTANCE.shutdown();
            return;
        }
        try {
            RtContext ctx = RtContext.currentOrNull();
            org.lwjgl.opengl.GL11.glFinish();
            if (ctx != null) {
                RtTerrain.shutdown(ctx);
            }
            RtWorkerPool.INSTANCE.shutdown();
            if (ctx != null) {
                ctx.waitIdle();
            }
            RtComposite.INSTANCE.destroy();
            RtEntityTextures.INSTANCE.reset(RtEntityTextures.maxTextures());
            RtBlockMaterials.INSTANCE.destroy();
            NgxRuntime.INSTANCE.shutdown(); // after everything that used DLSS
            if (ctx != null) {
                ctx.destroy();
            }
        } catch (Throwable t) {
            RtHosts.fail("shutting the renderer down failed", t);
        }
    }
}
