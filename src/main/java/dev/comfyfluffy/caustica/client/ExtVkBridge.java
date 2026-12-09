package dev.comfyfluffy.caustica.client;

//? if <26.4 {
import com.mojang.blaze3d.opengl.GlTexture;
//?}
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import dev.comfyfluffy.caustica.CausticaMod;
import dev.comfyfluffy.caustica.extvk.ExtVk;
import dev.comfyfluffy.caustica.extvk.ExtVkMesh;
import dev.comfyfluffy.caustica.mixin.GpuDeviceAccessor;
import dev.comfyfluffy.caustica.rt.host.RtHosts;
import dev.comfyfluffy.caustica.streamline.StreamlineRuntime;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;

/**
 * Connects {@link ExtVk} to this game version. This is the only class a port has to rewrite. It stays inactive
 * on Minecraft's own Vulkan backend, where Caustica renders directly.
 */
public final class ExtVkBridge {
    private static final int WATER = 0x3F76E4;
    private static final Matrix4f INVERSE = new Matrix4f();
    private static final float[] INVERSE_VALUES = new float[16];
    private static final BlockPos.MutableBlockPos POS = new BlockPos.MutableBlockPos();
    private static boolean checked;
    private static boolean cameraCaptured;
    private static double cameraX;
    private static double cameraY;
    private static double cameraZ;
    private static ClientLevel level;

    private ExtVkBridge() {
    }

    public static void tick(Minecraft client) {
        if (!checked) {
            checked = true;
            startOnOpenGl();
        }
        RtHosts.tick(client.level != null);
        if (!ExtVk.active()) {
            return;
        }
        if (client.level != level) {
            level = client.level;
            ExtVk.worldClosed();
        }
        if (level != null && client.player != null) {
            ExtVk.tick(ExtVkBridge::cell, client.player.getX(), client.player.getEyeY(), client.player.getZ());
        }
    }

    private static void startOnOpenGl() {
        Object backend = ((GpuDeviceAccessor) RenderSystem.getDevice()).caustica$getBackend();
        if (backend instanceof VulkanDevice) {
            return;
        }
        FabricLoader loader = FabricLoader.getInstance();
        ExtVk.start(loader.getGameDir(), true,
                "Caustica " + version(CausticaMod.MOD_ID) + ", Minecraft " + version("minecraft") + " (Fabric), backend "
                        + backend.getClass().getSimpleName() + ", Streamline loaded=" + StreamlineRuntime.initialized()
                        + ", Iris=" + loader.isModLoaded("iris") + ", Sodium=" + loader.isModLoaded("sodium")
                        + ", Super Resolution=" + loader.isModLoaded("super_resolution"),
                CausticaMod.LOGGER::info);
        RtHosts.connect();
    }

    private static String version(String modId) {
        return FabricLoader.getInstance().getModContainer(modId)
                .map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
    }

    /** {@code projection} is exactly what the world is drawn with, including view bobbing. */
    public static void captureCamera(Matrix4f projection, CameraRenderState camera) {
        if (!ExtVk.active()) {
            return;
        }
        projection.mul(camera.viewRotationMatrix, INVERSE).invert().get(INVERSE_VALUES);
        cameraX = camera.pos.x;
        cameraY = camera.pos.y;
        cameraZ = camera.pos.z;
        cameraCaptured = true;
    }

    /** After the world, before the hand and the interface. */
    public static void drawWorld(RenderTarget target) {
        if (!cameraCaptured) {
            return;
        }
        cameraCaptured = false;
        //? if <26.4 {
        if (target.getColorTexture() instanceof GlTexture texture) {
            ExtVk.render(INVERSE_VALUES, cameraX, cameraY, cameraZ, texture.glId(), target.width, target.height);
        }
        //?}
    }

    public static void stop() {
        ExtVk.stop();
    }

    /** Untextured on purpose: map colours exist in every game version and need no texture sharing. */
    private static int cell(int x, int y, int z) {
        BlockState state = level.getBlockState(POS.set(x, y, z));
        if (state.isAir()) {
            return 0;
        }
        int light = state.getLightEmission();
        if (!state.canOcclude()) {
            if (!state.getFluidState().isEmpty() && light == 0) {
                return ExtVkMesh.cell(WATER, 0);
            }
            if (light == 0 && !state.is(BlockTags.LEAVES)) {
                return 0;
            }
        }
        return ExtVkMesh.cell(state.getMapColor(level, POS).col, light);
    }
}
