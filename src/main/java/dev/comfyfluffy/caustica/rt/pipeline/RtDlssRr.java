package dev.comfyfluffy.caustica.rt.pipeline;

import dev.comfyfluffy.caustica.CausticaConfig;
import dev.comfyfluffy.caustica.CausticaMod;
import dev.comfyfluffy.caustica.rt.RtContext;
import dev.comfyfluffy.caustica.rt.accel.RtImage;
import dev.comfyfluffy.caustica.rt.host.RtHost;
import dev.comfyfluffy.caustica.rt.host.RtHosts;
import dev.comfyfluffy.caustica.ngx.NgxLibrary;
import dev.comfyfluffy.caustica.ngx.NgxRuntime;
import org.joml.Matrix4fc;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkDevice;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * DLSS Ray Reconstruction backend for the RT renderer. Runs the DLSSD (Ray Reconstruction) feature
 * over path-traced color + guide buffers (normals/roughness, diffuse/specular albedo, depth, motion
 * vectors, reflection motion vectors), denoising and upscaling (render res → display res) in one pass.
 */
public final class RtDlssRr {
    public static final RtDlssRr INSTANCE = new RtDlssRr();
    // Plain DLSS upscaling exists only through Streamline, which the external device does not use.
    public static boolean srOnly() { return CausticaConfig.Rt.DlssRr.SR_ONLY.value() && !RtHosts.external(); }
    private static VkDevice vkDevice() {
        RtHost host = RtHosts.current();
        return host == null ? null : host.vkDevice();
    }
    public static boolean enabled() {
        return CausticaConfig.Rt.DlssRr.ENABLED.value() && !RtHosts.off("dlss");
    }

    // DLSS feature flags. IsHDR (bit 0): color is linear HDR (rgba16f) — RR requires it ("HDR Color
    // required"). MVLowRes (bit 1): motion vectors are at render/input resolution, not display — RR
    // requires it ("Low resolution Motion Vectors required"). DepthInverted (bit 3): the depth guide is
    // HW reversed-Z (near=1, far=0). AutoExposure (bit 6): in HDR mode DLSS needs the scene exposure
    // (exposure texture or auto-estimate); without it the output is black, so let DLSS estimate exposure
    // from the color itself. MVs are unjittered, so no MV_JITTERED.
    private static final int FEATURE_FLAG_IS_HDR = 1 << 0;
    private static final int FEATURE_FLAG_MV_LOW_RES = 1 << 1;
    private static final int FEATURE_FLAG_DEPTH_INVERTED = 1 << 3;
    private static final int FEATURE_FLAG_AUTO_EXPOSURE = 1 << 6;
    private static final int FEATURE_FLAGS = FEATURE_FLAG_IS_HDR | FEATURE_FLAG_MV_LOW_RES
            | FEATURE_FLAG_DEPTH_INVERTED | FEATURE_FLAG_AUTO_EXPOSURE;
    // 0 = let the RR DLL pick its per-mode default preset.
    private static int renderPreset() {
        int requested = CausticaConfig.Rt.DlssRr.PRESET.value();
        // The bundled legacy NGX runtime is 310.7.0; do not advertise the new F
        // request as effective on this fallback. Streamline has its own D/E/F mapping.
        return requested == 4 || requested == 5 ? requested : 0;
    }

    public static int quality() {
        int free = CausticaConfig.Rt.DlssRr.FREE_SCALE.value();
        if (free <= 0) return CausticaConfig.Rt.DlssRr.QUALITY.value();
        // Free resolution: DLSS-RR accepts exactly one input size per mode (its min/max range is a single
        // point), so the mode is the one whose ratio is the smallest at or above the requested scale, and
        // DLSS outputs to a smaller intermediate image that is then stretched to the screen.
        return modeForScale(free / 100f);
    }

    private static int modeForScale(float s) {
        return s <= 0.334f ? 3 : s <= 0.5f ? 0 : s <= 0.58f ? 1 : s <= 0.667f ? 2 : 5;
    }

    private static float modeRatio(int quality) {
        return switch (quality) { case 3 -> 1f / 3f; case 0 -> 0.5f; case 1 -> 0.58f; case 2 -> 2f / 3f; default -> 1f; };
    }

    /** Key that changes whenever the render size the DLSS settings ask for changes. */
    public static int renderSizeKey() {
        return quality() * 1000 + Math.max(CausticaConfig.Rt.DlssRr.FREE_SCALE.value(), 0);
    }

    /**
     * Free resolution: the DLSS output size for the requested scale (DLSS renders at mode ratio x output,
     * which equals scale x display), or null when free resolution is off.
     */
    public static int[] freeOutputSize(int displayW, int displayH) {
        int free = CausticaConfig.Rt.DlssRr.FREE_SCALE.value();
        if (free <= 0) return null;
        float s = free / 100f;
        float k = Math.min(1f, s / modeRatio(modeForScale(s)));
        int w = Math.max(64, Math.min(displayW, Math.round(displayW * k)));
        int h = Math.max(64, Math.min(displayH, Math.round(displayH * k)));
        dev.comfyfluffy.caustica.CausticaMod.LOGGER.info("[DLSS-FREE] scale={}% mode={} dlssOutput={}x{} display={}x{}",
                free, quality(), w, h, displayW, displayH);
        return new int[] { w, h };
    }

    public static int[] applyFreeScale(int optimalW, int optimalH, int displayW, int displayH, int[] range) {
        return new int[] { optimalW, optimalH };
    }

    private NgxLibrary lib;
    private MemorySegment feature = MemorySegment.NULL;
    private boolean initialized;
    private boolean failed;
    private boolean loggedAvailable;

    private int featureRenderWidth = -1;
    private int featureRenderHeight = -1;
    private int featureDisplayWidth = -1;
    private int featureDisplayHeight = -1;
    private int featureQuality = Integer.MIN_VALUE;
    private int featurePreset = Integer.MIN_VALUE;

    private final ReconstructionRequestGate requestGate = new ReconstructionRequestGate();
    private void observeRequest(int displayWidth, int displayHeight) {
        if (requestGate.changed(displayWidth, displayHeight, quality(), srOnly() ? 100 + CausticaConfig.Rt.DlssRr.SR_PRESET.value() : CausticaConfig.Rt.DlssRr.PRESET.value())) {
            failed = false;
            resetHistory = true;
            RtStreamlineRr.INSTANCE.resetFailureLatch();
            RtStreamlineSr.INSTANCE.resetFailureLatch();
        }
    }

    private boolean resetHistory;
    private long lastFrameNanos;

    private RtDlssRr() {
    }

    /** Compact size summary for the perf log; never touches the GPU or the NGX runtime. */
    public String featureSizeSummary() {
        if (feature == null) {
            return "none";
        }
        return featureRenderWidth + "x" + featureRenderHeight + "->" + featureDisplayWidth + "x" + featureDisplayHeight;
    }

    /** Reset temporal accumulation across a world/dimension transition without recreating the feature. */
    public void requestHistoryReset() {
        if (dev.comfyfluffy.caustica.streamline.StreamlineRuntime.initialized()) {
            RtStreamlineRr.INSTANCE.requestHistoryReset();
            RtStreamlineSr.INSTANCE.requestHistoryReset();
        } else {
            resetHistory = true;
        }
    }

    /** External device only: ray reconstruction has given up, so frames must not be jittered for it. */
    public boolean unavailable() {
        return failed && RtHosts.external();
    }

    public boolean isReady() {
        if(dev.comfyfluffy.caustica.streamline.StreamlineRuntime.initialized())return RtStreamlineRr.INSTANCE.isReady();
        return initialized && !failed && !isNull(feature);
    }

    /**
     * Record a DLSS-RR evaluation: denoise + upscale the noisy path-traced color (at render res) using
     * the guide buffers, writing the display-res result into {@code out}. {@code jitterX/jitterY} is the
     * sub-pixel camera jitter applied to the primary ray this frame, in render pixels. Returns false
     * (disabling RR) on failure. MVs are already in render-pixel space (scale 1).
     */
    public boolean evaluate(long cmd, RtImage color, RtImage depth, RtImage motion,
                            RtImage diffuseAlbedo, RtImage specularAlbedo, RtImage normals,
                            RtImage specularMotion, RtImage out,
                            int renderWidth, int renderHeight, int displayWidth, int displayHeight,
                            float jitterX, float jitterY, Matrix4fc worldToView, Matrix4fc viewToClip) {
        if (!isReady()) {
            return false;
        }
        try {
            long now = System.nanoTime();
            float frameMs = lastFrameNanos == 0 ? 16.6f
                    : Math.clamp((now - lastFrameNanos) / 1_000_000.0f, 0.1f, 200.0f);
            lastFrameNanos = now;

            int rc;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment worldToViewMatrix = arena.allocate(ValueLayout.JAVA_FLOAT, 16);
                MemorySegment viewToClipMatrix = arena.allocate(ValueLayout.JAVA_FLOAT, 16);
                putNgxLeftMultiplyMatrix(worldToView, worldToViewMatrix);
                putNgxLeftMultiplyMatrix(viewToClip, viewToClipMatrix);
                rc = lib.evaluateDlssd(cmd, feature,
                        color.view, color.image, VK10.VK_FORMAT_R16G16B16A16_SFLOAT,
                        depth.view, depth.image, VK10.VK_FORMAT_R32_SFLOAT,
                        motion.view, motion.image, VK10.VK_FORMAT_R16G16_SFLOAT,
                        diffuseAlbedo.view, diffuseAlbedo.image, VK10.VK_FORMAT_R16G16B16A16_SFLOAT,
                        specularAlbedo.view, specularAlbedo.image, VK10.VK_FORMAT_R16G16B16A16_SFLOAT,
                        normals.view, normals.image, VK10.VK_FORMAT_R16G16B16A16_SFLOAT,
                        specularMotion.view, specularMotion.image, VK10.VK_FORMAT_R16G16_SFLOAT,
                        0L, 0L, 0,
                        out.view, out.image, VK10.VK_FORMAT_R16G16B16A16_SFLOAT,
                        renderWidth, renderHeight, displayWidth, displayHeight,
                        // jitter in render pixels; MVs are already in render-pixel units, so MV scale = 1.
                        jitterX, jitterY, 1.0f, 1.0f, resetHistory ? 1 : 0, frameMs,
                        worldToViewMatrix, viewToClipMatrix);
            }
            resetHistory = false;
            if (NgxRuntime.ngxFailed(rc)) {
                throw new IllegalStateException("ngxshim_evaluate_dlssd failed: 0x" + Integer.toHexString(rc)
                        + " last=0x" + Integer.toHexString(lib.lastResult()));
            }
            return true;
        } catch (Throwable t) {
            failed = true;
            RtHosts.error(dev.comfyfluffy.caustica.extvk.ExtVkMonitor.Module.DLSS, "evaluating DLSS ray reconstruction failed", t);
            CausticaMod.LOGGER.error("DLSS-RR evaluate failed; RT composite continues without it", t);
            return false;
        }
    }

    /**
     * Asks NGX what render resolution the current quality mode expects for the given display size.
     * Returns {@code null} only when RR is off (or already disabled from an earlier failure elsewhere)
     * — in that state there is no feature to query and the caller should trace at full resolution.
     * Once RR is active, a failed query (stale shim, old driver, bad NGX result) throws instead of
     * silently falling back, so a broken render/display sync is never masked.
     */
    public int[] queryOptimalRenderSize(int displayWidth, int displayHeight) {
        observeRequest(displayWidth, displayHeight);
        if (srOnly()) return RtStreamlineSr.INSTANCE.queryOptimalRenderSize(displayWidth, displayHeight);
        if(dev.comfyfluffy.caustica.streamline.StreamlineRuntime.initialized())return RtStreamlineRr.INSTANCE.queryOptimalRenderSize(displayWidth,displayHeight);
        if (!enabled() || failed) {
            return null;
        }
        VkDevice device = vkDevice();
        if (device == null) {
            return null;
        }
        try {
            ensureInitialized(device);
        } catch (Throwable t) {
            if (!RtHosts.external()) throw t;
            failed = true; // trace at full resolution without it; noisy, but it works
            RtHosts.error(dev.comfyfluffy.caustica.extvk.ExtVkMonitor.Module.DLSS, "DLSS ray reconstruction is unavailable; the picture will be noisy", t);
            return null;
        }
        if (!lib.hasQueryOptimalDlssd()) {
            throw new IllegalStateException("ngxshim is missing ngxshim_query_optimal_dlssd (stale native shim)");
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment outWidth = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment outHeight = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment outSharpness = arena.allocate(ValueLayout.JAVA_FLOAT);
            int rc = lib.queryOptimalDlssd(displayWidth, displayHeight, quality(), outWidth, outHeight, outSharpness);
            if (NgxRuntime.ngxFailed(rc)) {
                throw new IllegalStateException("ngxshim_query_optimal_dlssd failed: 0x" + Integer.toHexString(rc));
            }
            int renderWidth = outWidth.get(ValueLayout.JAVA_INT, 0);
            int renderHeight = outHeight.get(ValueLayout.JAVA_INT, 0);
            if (renderWidth <= 0 || renderHeight <= 0) {
                throw new IllegalStateException(
                        "ngxshim_query_optimal_dlssd returned invalid render size " + renderWidth + "x" + renderHeight);
            }
            return new int[] { renderWidth, renderHeight };
        }
    }

    /**
     * Ensure NGX is initialized and an RR feature exists for the given resolutions, creating it into
     * the supplied recording command buffer. Returns false (and disables itself) on any failure so the
     * caller falls back to the non-RR path.
     */
    public boolean ensureFeature(long cmd, int renderWidth, int renderHeight, int displayWidth, int displayHeight) {
        observeRequest(displayWidth, displayHeight);
        if (srOnly()) return RtStreamlineSr.INSTANCE.ensureFeature(cmd,renderWidth,renderHeight,displayWidth,displayHeight);
        if(dev.comfyfluffy.caustica.streamline.StreamlineRuntime.initialized())return RtStreamlineRr.INSTANCE.ensureFeature(cmd,renderWidth,renderHeight,displayWidth,displayHeight);
        if (!enabled() || failed) {
            return false;
        }
        VkDevice device = vkDevice();
        if (device == null) {
            return false;
        }
        try {
            ensureInitialized(device);
            int quality = quality();
            int preset = renderPreset();
            if (featureRenderWidth != renderWidth || featureRenderHeight != renderHeight
                    || featureDisplayWidth != displayWidth || featureDisplayHeight != displayHeight
                    || featureQuality != quality || featurePreset != preset
                    || isNull(feature)) {
                releaseFeature(device);
                feature = lib.createDlssd(cmd, renderWidth, renderHeight, displayWidth, displayHeight,
                        quality, FEATURE_FLAGS, preset);
                if (isNull(feature)) {
                    throw new IllegalStateException("ngxshim_create_dlssd failed: last=0x"
                            + Integer.toHexString(lib.lastResult()));
                }
                featureRenderWidth = renderWidth;
                featureRenderHeight = renderHeight;
                featureDisplayWidth = displayWidth;
                featureDisplayHeight = displayHeight;
                featureQuality = quality;
                featurePreset = preset;
                resetHistory = true; // a fresh feature has no temporal history
                CausticaMod.LOGGER.info("DLSS-RR feature created: {}x{} -> {}x{} (quality {}, preset {})",
                        renderWidth, renderHeight, displayWidth, displayHeight, quality, preset);
            }
            return true;
        } catch (Throwable t) {
            failed = true;
            RtHosts.error(dev.comfyfluffy.caustica.extvk.ExtVkMonitor.Module.DLSS, "setting up DLSS ray reconstruction failed", t);
            CausticaMod.LOGGER.error("DLSS-RR setup failed; RT composite continues without it", t);
            return false;
        }
    }

    private void ensureInitialized(VkDevice device) {
        if (initialized) {
            return;
        }
        // NGX init/shutdown is owned by the shared NgxRuntime so RR and Frame Generation can coexist
        // (releasing the RR feature must not tear NGX down while FG still holds a handle).
        lib = NgxRuntime.INSTANCE.acquire(device);
        if (lib == null) {
            throw new IllegalStateException("NGX runtime unavailable; DLSS-RR cannot initialize");
        }
        boolean available = lib.dlssdAvailable();
        if (!loggedAvailable) {
            loggedAvailable = true;
            CausticaMod.LOGGER.info("DLSS Ray Reconstruction available: {}", available);
        }
        if (!available) {
            throw new IllegalStateException("DLSS Ray Reconstruction is not available on this system");
        }
        initialized = true;
    }

    /**
     * Release the RR feature. Does NOT shut down NGX — that is the shared {@link NgxRuntime}'s job at device
     * teardown ({@code NgxRuntime.shutdown()} in {@code CausticaClient.shutdownRt}), so FG can keep using NGX.
     */
    public void destroy() {
        if(dev.comfyfluffy.caustica.streamline.StreamlineRuntime.initialized()){RtStreamlineRr.INSTANCE.destroy();RtStreamlineSr.INSTANCE.destroy();return;}
        VkDevice device = vkDevice();
        if (device != null) {
            releaseFeature(device);
        }
        initialized = false;
        failed = false;
        resetHistory = true;
        lastFrameNanos = 0L;
        lib = null;
    }

    private void releaseFeature(VkDevice device) {
        if (!isNull(feature)) {
            RtContext ctx = RtContext.currentOrNull();
            if (ctx != null && ctx.vk() == device) {
                ctx.waitIdle();
            } else {
                VK10.vkDeviceWaitIdle(device);
            }
            lib.release(feature);
            feature = MemorySegment.NULL;
        }
        featureRenderWidth = -1;
        featureRenderHeight = -1;
        featureDisplayWidth = -1;
        featureDisplayHeight = -1;
        featureQuality = Integer.MIN_VALUE;
        featurePreset = Integer.MIN_VALUE;
    }

    private static boolean isNull(MemorySegment segment) {
        return segment == null || segment.equals(MemorySegment.NULL);
    }

    private static void putNgxLeftMultiplyMatrix(Matrix4fc m, MemorySegment dst) {
        // NGX wants row-major matrices used with left-multiplied row vectors. Our JOML/GLSL matrices are
        // used with column vectors, so the equivalent NGX matrix is the transpose; JOML's normal storage
        // order is exactly row-major storage of that transpose.
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 0, m.m00());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 1, m.m01());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 2, m.m02());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 3, m.m03());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 4, m.m10());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 5, m.m11());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 6, m.m12());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 7, m.m13());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 8, m.m20());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 9, m.m21());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 10, m.m22());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 11, m.m23());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 12, m.m30());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 13, m.m31());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 14, m.m32());
        dst.setAtIndex(ValueLayout.JAVA_FLOAT, 15, m.m33());
    }
}
