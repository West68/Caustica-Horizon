package dev.comfyfluffy.caustica.forge;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.comfyfluffy.caustica.CausticaMod;
import dev.comfyfluffy.caustica.rt.entity.RtFirstPerson;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraftforge.client.event.RenderHandEvent;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * The hands and held items enter the ray traced picture, as in 26.2: before the world is traced they are drawn the
 * way GameRenderer.renderItemInHand draws them (its hand projection, hurt tilt and view bobbing), but into the
 * ray tracer; the game's own hand pass is then skipped. Items of other mods are tried as well; one that captures
 * nothing is left to the game's own pass.
 */
final class FirstPersonHands {
    private static final Matrix4f REVERSE_DEPTH = new Matrix4f().m22(-0.5f).m32(0.5f);
    /** Switched in the settings, effective at once. */
    static volatile boolean enabled = true;
    private static boolean drawing;
    private static boolean failed;

    private FirstPersonHands() {
    }

    /** {@code view} is the camera rotation. Before the world is traced. */
    static void capture(Matrix4fc view, float partial) {
        RtFirstPerson.clear();
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (!enabled || failed || player == null || !wanted(mc, player)) {
            return;
        }
        PoseStack poses = new PoseStack();
        // Camera-relative world orientation, which the ray tracer turns back with the view.
        Matrix4f inverse = new Matrix4f(view).invert();
        poses.last().pose().set(inverse);
        poses.last().normal().set(new org.joml.Matrix3f().set(inverse));
        bobHurt(mc, poses, partial);
        if (mc.options.bobView().get()) {
            bobView(mc, poses, partial);
        }
        var target = RtFirstPerson.begin();
        drawing = true;
        CaptureBuffers.begin(target);
        CaptureBuffers.hands = true;
        CaptureBuffers.aimed = taczAimed(player, partial);
        boolean done = false;
        try {
            mc.getEntityRenderDispatcher().getItemInHandRenderer().renderHandsWithItems(partial, poses,
                    CaptureBuffers.active(), player, mc.getEntityRenderDispatcher().getPackedLightCoords(player, partial));
            done = true;
        } catch (RuntimeException e) {
            failed = true;
            CausticaMod.LOGGER.warn("[Caustica RT] drawing the hands for the ray tracer failed; the game draws them again", e);
        } finally {
            CaptureBuffers.hands = false;
            CaptureBuffers.end();
            drawing = false;
            if (done) {
                Matrix4f hand = mc.gameRenderer.getProjectionMatrix(handFov(mc, partial));
                RtFirstPerson.end(new Matrix4f(REVERSE_DEPTH).mul(hand));
                checkModded(player, RtFirstPerson.captured());
            } else {
                RtFirstPerson.cancel();
            }
        }
    }

    private static java.lang.reflect.Method fromLocalPlayer, aimingProgress;
    private static boolean aimFailed;

    /** TaCZ's aiming-down-sights progress is nearly complete (no TaCZ: false). */
    private static boolean taczAimed(LocalPlayer player, float partial) {
        if (aimFailed) {
            return false;
        }
        try {
            if (fromLocalPlayer == null) {
                Class<?> op = Class.forName("com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator");
                fromLocalPlayer = op.getMethod("fromLocalPlayer", LocalPlayer.class);
                aimingProgress = op.getMethod("getClientAimingProgress", float.class);
            }
            Object operator = fromLocalPlayer.invoke(null, player);
            return operator != null && (Float) aimingProgress.invoke(operator, partial) > 0.9f;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            aimFailed = true;
            return false;
        }
    }

    private static java.lang.reflect.Method getFov;
    private static boolean fovFailed;

    /** The field of view the game's hand pass uses (GameRenderer.getFov(camera, partial, false)): 70, unless a mod
     *  changes it there (TaCZ sets its own gun model field of view and aiming zoom). */
    private static double handFov(Minecraft mc, float partial) {
        if (!fovFailed) {
            try {
                if (getFov == null) {
                    getFov = net.minecraftforge.fml.util.ObfuscationReflectionHelper.findMethod(
                            net.minecraft.client.renderer.GameRenderer.class, "m_109141_",
                            net.minecraft.client.Camera.class, float.class, boolean.class);
                }
                return (Double) getFov.invoke(mc.gameRenderer, mc.gameRenderer.getMainCamera(), partial, false);
            } catch (ReflectiveOperationException | RuntimeException e) {
                fovFailed = true;
                CausticaMod.LOGGER.warn("[Caustica RT] reading the hand field of view failed; using 70", e);
            }
        }
        return 70.0;
    }

    /** The game's own hand pass, after the picture: skipped when the hands are already in it. */
    static void onRenderHand(RenderHandEvent event) {
        if (!drawing && RtFirstPerson.captured()) {
            event.setCanceled(true);
        }
    }

    /** When the game would draw hands (GameRenderer.renderLevel), and only what can be captured. */
    private static boolean wanted(Minecraft mc, LocalPlayer player) {
        return mc.options.getCameraType().isFirstPerson() && mc.getCameraEntity() == player && !player.isSleeping()
                && !mc.options.hideGui && mc.gameMode != null && mc.gameMode.getPlayerMode() != GameType.SPECTATOR
                && !shunned(player.getMainHandItem()) && !shunned(player.getOffhandItem());
    }

    /** Items of other mods are tried in the ray tracer too (TaCZ's guns among them). An item whose capture came
     *  back empty is left to the game's own pass from then on, so it never vanishes. */
    private static final java.util.Set<net.minecraft.world.item.Item> SHUNNED = new java.util.HashSet<>();
    private static final java.util.Set<net.minecraft.world.item.Item> LOGGED = new java.util.HashSet<>();

    private static boolean shunned(ItemStack stack) {
        return !vanilla(stack) && SHUNNED.contains(stack.getItem());
    }

    /** After a capture: note modded items whose geometry did not arrive. */
    private static void checkModded(LocalPlayer player, boolean captured) {
        for (ItemStack stack : new ItemStack[] {player.getMainHandItem(), player.getOffhandItem()}) {
            if (vanilla(stack)) {
                continue;
            }
            net.minecraft.world.item.Item item = stack.getItem();
            if (!captured) {
                SHUNNED.add(item);
            }
            if (LOGGED.add(item)) {
                CausticaMod.LOGGER.info("[Caustica RT] first-person modded item {}: {}", BuiltInRegistries.ITEM.getKey(item),
                        captured ? "drawn by the ray tracer" : "nothing captured, the game draws it");
            }
        }
    }

    private static boolean vanilla(ItemStack stack) {
        return stack.isEmpty() || "minecraft".equals(BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace());
    }

    /** As GameRenderer.bobHurt. */
    private static void bobHurt(Minecraft mc, PoseStack poses, float partial) {
        if (!(mc.getCameraEntity() instanceof LivingEntity living)) {
            return;
        }
        float hurt = living.hurtTime - partial;
        if (living.isDeadOrDying()) {
            float death = Math.min(living.deathTime + partial, 20.0f) / 20.0f;
            poses.mulPose(Axis.ZP.rotationDegrees(40.0f - 8000.0f / (death + 200.0f)));
        }
        if (hurt < 0.0f) {
            return;
        }
        hurt /= living.hurtDuration;
        hurt = Mth.sin(hurt * hurt * hurt * hurt * (float) Math.PI);
        float direction = living.getHurtDir();
        poses.mulPose(Axis.YP.rotationDegrees(-direction));
        poses.mulPose(Axis.ZP.rotationDegrees((float) (-hurt * 14.0 * mc.options.damageTiltStrength().get())));
        poses.mulPose(Axis.YP.rotationDegrees(direction));
    }

    /** As GameRenderer.bobView. */
    private static void bobView(Minecraft mc, PoseStack poses, float partial) {
        if (!(mc.getCameraEntity() instanceof Player player)) {
            return;
        }
        float step = player.walkDist - player.walkDistO;
        float walked = -(player.walkDist + step * partial);
        float bob = Mth.lerp(partial, player.oBob, player.bob);
        poses.translate(Mth.sin(walked * (float) Math.PI) * bob * 0.5f, -Math.abs(Mth.cos(walked * (float) Math.PI) * bob), 0.0f);
        poses.mulPose(Axis.ZP.rotationDegrees(Mth.sin(walked * (float) Math.PI) * bob * 3.0f));
        poses.mulPose(Axis.XP.rotationDegrees(Math.abs(Mth.cos(walked * (float) Math.PI - 0.2f) * bob) * 5.0f));
    }
}
