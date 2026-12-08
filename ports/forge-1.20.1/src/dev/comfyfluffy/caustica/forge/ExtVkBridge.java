package dev.comfyfluffy.caustica.forge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import dev.comfyfluffy.caustica.extvk.ExtVk;
import dev.comfyfluffy.caustica.extvk.ExtVkWindow;
import dev.comfyfluffy.caustica.extvk.ExtVkMesh;
import dev.comfyfluffy.caustica.legacy.LegacyGame;
import dev.comfyfluffy.caustica.rt.entity.RtEntityCollector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.ModelEvent;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.RenderNameTagEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLLoader;
import net.minecraftforge.fml.loading.FMLPaths;
import org.joml.Matrix4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Forge 1.20.1 counterpart of {@code client/ExtVkBridge} in the main source tree. Written with Mojang's names;
 * build.py turns them into the names Forge uses at runtime. The full renderer (mode=caustica) is in
 * {@link FullRenderer}; only it needs the mixins.
 */
final class ExtVkBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("Caustica");
    private static final int WATER = 0x3F76E4;
    private static final Matrix4f INVERSE = new Matrix4f();
    private static final Matrix4f VIEW = new Matrix4f();
    private static final float[] INVERSE_VALUES = new float[16];
    private static final BlockPos.MutableBlockPos POS = new BlockPos.MutableBlockPos();
    /** Set by mods through Forge's camera angle event; the game turns the view by it before pitch and yaw. */
    private static float roll;
    private static boolean checked;
    private static ClientLevel world;

    private ExtVkBridge() {
    }

    /**
     * The ray traced picture replaces the game's this frame: the renderer runs and the hardware ray tracing option
     * (switchable in game) is on. Off: everything stays the game's own picture.
     */
    static boolean tracing() {
        return ExtVk.fullStarted() && dev.comfyfluffy.caustica.rt.RtComposite.enabled();
    }

    static void register(IEventBus modBus) {
        ExtVkOptions.loadLive();
        dev.comfyfluffy.caustica.legacy.SharedBuffers.begin = CaptureBuffers::begin;
        dev.comfyfluffy.caustica.legacy.SharedBuffers.end = CaptureBuffers::end;
        dev.comfyfluffy.caustica.legacy.SharedBuffers.pending = DirectDraws::pending;
        dev.comfyfluffy.caustica.legacy.SharedBuffers.replay = DirectDraws::replay;
        // Before any other mod handles a world stage: what they draw directly is theirs (see DirectDraws).
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST, (RenderLevelStageEvent event) -> {
            if (ExtVkBridge.tracing()) {
                GlWorldTimer.stage(stageIndex(event.getStage())); // this stage's GPU time, before anything draws
            }
            if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_CUTOUT_BLOCKS && ExtVkBridge.tracing()) {
                GlFallback.snapshotTerrain(Minecraft.getInstance().getMainRenderTarget()); // before mods draw here
            }
            DirectDraws.stageBegin(event.getStage());
        });
        modBus.addListener((ModelEvent.BakingCompleted event) -> FullRenderer.modelsCompleted());
        MinecraftForge.EVENT_BUS.addListener(ExtVkBridge::onFrame);
        // First, before any mod draws its part of the interface: the picture without it, for frame generation.
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST, (RenderGuiEvent.Pre event) -> PresentHooks.beforeInterface());
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, ExtVkBridge::onNameTag);
        MinecraftForge.EVENT_BUS.addListener(ExtVkBridge::onTick);
        // Last, so that everything other mods draw into the world is already there.
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, ExtVkBridge::onRender);
        MinecraftForge.EVENT_BUS.addListener(ExtVkBridge::onShutdown);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST, FirstPersonHands::onRenderHand);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST,
                (net.minecraftforge.client.event.ViewportEvent.ComputeCameraAngles event) -> roll = event.getRoll());
        MinecraftForge.EVENT_BUS.addListener(ExtVkBridge::addOptionsEntry);
    }

    private static void onFrame(TickEvent.RenderTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            ExtVkWindow.renderStart();
            WorldOverlays.frameStart();
            GlFallback.frameStart();
            GlWorldTimer.reset();
            DirectDraws.frameStart();
            EndOfDaysCompat.frame();
            dev.comfyfluffy.caustica.rt.entity.RtFirstPerson.clear();
            FullRenderer.frameStart();
        } else {
            FullRenderer.frameEnd();
        }
    }

    /** Name tags always face the camera, so they must not become part of an entity's shape. */
    private static void onNameTag(RenderNameTagEvent event) {
        if (ExtVkBridge.tracing() && RtEntityCollector.capturing()) {
            event.setResult(Event.Result.DENY);
        } else if (ExtVkBridge.tracing()) {
            WorldOverlays.onNameTag(event); // drawn again over the ray traced picture
        }
    }

    private static void onTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.START) {
            return;
        }
        if (!checked) {
            checked = true; // the window and its OpenGL context exist by now
            ModList mods = ModList.get();
            ExtVk.start(FMLPaths.GAMEDIR.get(), true,
                    "Caustica " + mods.getModContainerById("caustica")
                            .map(mod -> mod.getModInfo().getVersion().toString()).orElse("unknown")
                            + ", Minecraft " + FMLLoader.versionInfo().mcVersion() + ", Forge " + FMLLoader.versionInfo().forgeVersion()
                            + ", Oculus=" + mods.isLoaded("oculus") + ", Embeddium=" + mods.isLoaded("embeddium")
                            + ", Super Resolution=" + mods.isLoaded("super_resolution")
                            + ", Accelerated Rendering=" + mods.isLoaded("acceleratedrendering"),
                    LOGGER::info);
            FullRenderer.connect();
        }
        FullRenderer.tick(Minecraft.getInstance().level != null);
        FlywheelCompat.tick();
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
        DirectDraws.stageEnd(); // the last listener of every stage
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY) {
            if (ExtVkBridge.tracing()) {
                GlWorldTimer.worldStart();
            }
            return;
        }
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) {
            if (ExtVkBridge.tracing()) {
                GlFallback.snapshotDepth(Minecraft.getInstance().getMainRenderTarget());
            }
            return;
        }
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            return;
        }
        // In 1.20.1 the pose stack of AFTER_LEVEL is the projection's (bobbing), not the camera's: the rotation
        // is rebuilt the way GameRenderer.renderLevel applies it (pitch, then yaw + 180; Forge's angle event
        // writes its values back into the camera).
        var cam = event.getCamera();
        VIEW.rotationZ((float) Math.toRadians(roll)).rotateX((float) Math.toRadians(cam.getXRot())).rotateY((float) Math.toRadians(cam.getYRot() + 180.0f));
        if (ExtVkBridge.tracing()) {
            GlWorldTimer.worldEnd();
            Vec3 at = cam.getPosition();
            LegacyGame.setPartialTick(event.getPartialTick());
            FirstPersonHands.capture(VIEW, event.getPartialTick());
            dev.comfyfluffy.caustica.rt.host.RtHosts.askForDepth(); // the outline hides behind the traced hand (GlFallback.tracedDepth)
            RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
            GlFallback.snapshotColor(main);
            DirectDraws.setView(VIEW);
            FullRenderer.drawWorld(event.getProjectionMatrix(), VIEW, at.x(), at.y(), at.z(), main);
            // HDR: the world as the ray tracer put it in, before anything is drawn over it (ExtVkHdr).
            dev.comfyfluffy.caustica.extvk.ExtVk.hdrCaptureWorld(main.frameBufferId, main.width, main.height);
            GlFallback.composite(main, event.getProjectionMatrix());
            main.bindWrite(true);
            GlFallback.tracedDepth(main, event.getProjectionMatrix());
            GlFallback.outlineBlockDepth(main, event.getProjectionMatrix(), VIEW, at);
            WorldOverlays.draw(VIEW, at);
        }
        if (!ExtVk.active()) {
            return;
        }
        // The projection already contains view bobbing; VIEW only holds the camera rotation.
        event.getProjectionMatrix().mul(VIEW, INVERSE).invert().get(INVERSE_VALUES);
        Vec3 camera = event.getCamera().getPosition();
        RenderTarget target = Minecraft.getInstance().getMainRenderTarget();
        ExtVk.render(INVERSE_VALUES, camera.x(), camera.y(), camera.z(), target.getColorTextureId(), target.width, target.height);
    }

    /**
     * Like 26.2's EnhancedOptionsEntryMixin: centred under the Telemetry / Credits row of the options screen; the
     * Done button moves down a row to make room. Top right if those buttons are not there.
     */
    private static void addOptionsEntry(net.minecraftforge.client.event.ScreenEvent.Init.Post event) {
        if (!(event.getScreen() instanceof net.minecraft.client.gui.screens.OptionsScreen screen)) {
            return;
        }
        int width = 150;
        int bottom = -1;
        net.minecraft.client.gui.components.AbstractWidget done = null;
        for (var child : event.getListenersList()) {
            if (child instanceof net.minecraft.client.gui.components.AbstractWidget w
                    && w.getMessage().getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents t) {
                if (t.getKey().startsWith("options.telemetry") || t.getKey().equals("options.credits_and_attribution")) {
                    bottom = Math.max(bottom, w.getY() + w.getHeight());
                } else if (t.getKey().equals("gui.done")) {
                    done = w;
                }
            }
        }
        var entry = net.minecraft.client.gui.components.Button.builder(
                        net.minecraft.network.chat.Component.translatable("caustica.enhanced.entry"),
                        b -> Minecraft.getInstance().setScreen(new dev.comfyfluffy.caustica.client.LegacyOptionsScreen(screen)))
                .size(width, 20).build();
        if (bottom < 0) {
            entry.setPosition(Math.max(4, screen.width - width - 8), 6);
        } else {
            entry.setPosition(screen.width / 2 - width / 2, bottom + 4);
            if (done != null && done.getY() < bottom + 28) {
                done.setY(bottom + 28);
            }
        }
        event.addListener(entry);
    }

    private static void onShutdown(GameShuttingDownEvent event) {
        FullRenderer.shutdown();
        ExtVk.stop();
    }

    /**
     * The interval a level stage opens (see {@link GlWorldTimer#STAGES}); {@code STAGES.length} for AFTER_LEVEL,
     * which only closes the last one, and -1 for a stage that is not measured. Compared by name: the source
     * conversion for this port does not keep enum constants usable in switch labels.
     */
    private static RenderLevelStageEvent.Stage[] stageOrder;

    static int stageIndex(RenderLevelStageEvent.Stage stage) {
        // Compared by identity: on 1.20.1 a stage's toString() is its registry name ("minecraft:after_sky").
        if (stageOrder == null) {
            stageOrder = new RenderLevelStageEvent.Stage[]{RenderLevelStageEvent.Stage.AFTER_SKY,
                    RenderLevelStageEvent.Stage.AFTER_SOLID_BLOCKS,
                    RenderLevelStageEvent.Stage.AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS,
                    RenderLevelStageEvent.Stage.AFTER_CUTOUT_BLOCKS, RenderLevelStageEvent.Stage.AFTER_ENTITIES,
                    RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES,
                    RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS,
                    RenderLevelStageEvent.Stage.AFTER_TRIPWIRE_BLOCKS, RenderLevelStageEvent.Stage.AFTER_PARTICLES,
                    RenderLevelStageEvent.Stage.AFTER_WEATHER, RenderLevelStageEvent.Stage.AFTER_LEVEL};
        }
        for (int i = 0; i < stageOrder.length; i++) {
            if (stageOrder[i] == stage) {
                return i;
            }
        }
        return -1;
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
