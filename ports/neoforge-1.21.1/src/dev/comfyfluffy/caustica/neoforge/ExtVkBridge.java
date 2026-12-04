package dev.comfyfluffy.caustica.neoforge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import dev.comfyfluffy.caustica.extvk.ExtVk;
import dev.comfyfluffy.caustica.extvk.ExtVkMesh;
import dev.comfyfluffy.caustica.rt.entity.RtEntityCollector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import org.joml.Matrix4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * NeoForge 1.21.1 counterpart of {@code client/ExtVkBridge} in the main source tree. NeoForge uses Mojang's
 * names at runtime. The full renderer (mode=caustica) is in {@link FullRenderer}; only it needs the mixins.
 */
final class ExtVkBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("Caustica");
    private static final int WATER = 0x3F76E4;
    private static final Matrix4f INVERSE = new Matrix4f();
    private static final float[] INVERSE_VALUES = new float[16];
    private static final BlockPos.MutableBlockPos POS = new BlockPos.MutableBlockPos();
    private static boolean checked;
    private static ClientLevel world;

    private ExtVkBridge() {
    }

    static void register(IEventBus modBus) {
        modBus.addListener((ModelEvent.BakingCompleted event) -> FullRenderer.modelsCompleted());
        // Name tags always face the camera, so they must not become part of an entity's shape.
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, (RenderNameTagEvent event) -> {
            if (ExtVk.fullStarted() && RtEntityCollector.capturing()) {
                event.setCanRender(TriState.FALSE);
            }
        });
        NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Pre event) -> FullRenderer.frameStart());
        NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Post event) -> FullRenderer.frameEnd());
        NeoForge.EVENT_BUS.addListener(ExtVkBridge::onTick);
        // Last, so that everything other mods draw into the world is already there.
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, ExtVkBridge::onRender);
        NeoForge.EVENT_BUS.addListener(ExtVkBridge::onShutdown);
    }

    private static void onTick(ClientTickEvent.Pre event) {
        if (!checked) {
            checked = true; // the window and its OpenGL context exist by now
            ModList mods = ModList.get();
            ExtVk.start(FMLPaths.GAMEDIR.get(), true,
                    "Caustica " + mods.getModContainerById("caustica")
                            .map(mod -> mod.getModInfo().getVersion().toString()).orElse("unknown")
                            + ", Minecraft " + FMLLoader.versionInfo().mcVersion() + ", NeoForge " + FMLLoader.versionInfo().neoForgeVersion()
                            + ", Iris=" + mods.isLoaded("iris") + ", Sodium=" + mods.isLoaded("sodium")
                            + ", Super Resolution=" + mods.isLoaded("super_resolution")
                            + ", Accelerated Rendering=" + mods.isLoaded("acceleratedrendering"),
                    LOGGER::info);
            FullRenderer.connect();
        }
        FullRenderer.tick(Minecraft.getInstance().level != null);
        if (!ExtVk.active()) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client.level != world) {
            world = client.level;
            ExtVk.worldClosed();
        }
        LocalPlayer self = client.player;
        if (world != null && self != null) {
            ExtVk.tick(ExtVkBridge::cell, self.getX(), self.getEyeY(), self.getZ());
        }
    }

    /** AFTER_LEVEL fires once the world is complete and before the hand is drawn. */
    private static void onRender(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            return;
        }
        if (ExtVk.fullStarted()) {
            Vec3 at = event.getCamera().getPosition();
            FullRenderer.drawWorld(event.getProjectionMatrix(), event.getModelViewMatrix(), at.x(), at.y(), at.z(),
                    Minecraft.getInstance().getMainRenderTarget());
        }
        if (!ExtVk.active()) {
            return;
        }
        // The projection already contains view bobbing; the model view only holds the camera rotation.
        event.getProjectionMatrix().mul(event.getModelViewMatrix(), INVERSE).invert().get(INVERSE_VALUES);
        Vec3 camera = event.getCamera().getPosition();
        RenderTarget target = Minecraft.getInstance().getMainRenderTarget();
        ExtVk.render(INVERSE_VALUES, camera.x(), camera.y(), camera.z(), target.getColorTextureId(), target.width, target.height);
    }

    private static void onShutdown(GameShuttingDownEvent event) {
        FullRenderer.shutdown();
        ExtVk.stop();
    }

    private static int cell(int x, int y, int z) {
        BlockState state = world.getBlockState(POS.set(x, y, z));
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
        return ExtVkMesh.cell(state.getMapColor(world, POS).col, light);
    }
}
