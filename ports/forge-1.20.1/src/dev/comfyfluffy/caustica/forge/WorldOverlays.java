package dev.comfyfluffy.caustica.forge;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.comfyfluffy.caustica.CausticaMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraftforge.client.ForgeHooksClient;
import net.minecraftforge.client.event.RenderNameTagEvent;
import net.minecraftforge.eventbus.api.Event;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * What the game draws into the world on top of it: the block outline and name tags. The ray traced picture
 * replaces everything the game drew, but not its depth buffer, so both are drawn again afterwards, the way the game
 * draws them, and hide behind the world as before. Name tags of the game's own pass are taken over (recorded and
 * held back), then drawn after the picture.
 */
final class WorldOverlays {
    private static final List<Tag> TAGS = new ArrayList<>();
    private static Method shouldShowName;
    private static boolean shouldShowNameFailed;

    private record Tag(Entity entity, Component text, Matrix4f pose, int light) {
    }

    private WorldOverlays() {
    }

    static void frameStart() {
        TAGS.clear();
    }

    /** During the game's own entity pass: keep the name tags it would draw, and draw them later. */
    static void onNameTag(RenderNameTagEvent event) {
        if (event.getResult() == Event.Result.DENY) {
            return;
        }
        Entity entity = event.getEntity();
        if (event.getResult() != Event.Result.ALLOW && !shouldShowName(event.getEntityRenderer(), entity)) {
            return;
        }
        TAGS.add(new Tag(entity, event.getContent(), new Matrix4f(event.getPoseStack().last().pose()), event.getPackedLight()));
        event.setResult(Event.Result.DENY);
    }

    private static boolean shouldShowName(EntityRenderer<?> renderer, Entity entity) {
        if (!shouldShowNameFailed) {
            try {
                if (shouldShowName == null) {
                    try {
                        shouldShowName = net.minecraftforge.fml.util.ObfuscationReflectionHelper.findMethod(
                                EntityRenderer.class, "m_6512_", Entity.class);
                    } catch (RuntimeException e) {
                        Method fallback = EntityRenderer.class.getDeclaredMethod("shouldShowName", Entity.class);
                        fallback.setAccessible(true);
                        shouldShowName = fallback;
                    }
                }
                return (boolean) shouldShowName.invoke(renderer, entity);
            } catch (ReflectiveOperationException | RuntimeException e) {
                shouldShowNameFailed = true;
                shouldShowName = null;
                CausticaMod.LOGGER.warn("[Caustica RT] name tags: the game's visibility check is not reachable; showing custom names only", e);
            }
        }
        return entity.shouldShowName();
    }

    /** After the ray traced picture, before the hand. {@code view} is the camera rotation. */
    static void draw(Matrix4fc view, Vec3 camera) {
        Minecraft mc = Minecraft.getInstance();
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        try {
            outline(mc, view, camera, buffers);
            debugLines(mc, view, camera, buffers);
            nameTags(mc, buffers);
        } catch (RuntimeException e) {
            CausticaMod.LOGGER.warn("[Caustica RT] drawing the block outline or name tags failed", e);
        } finally {
            TAGS.clear();
            buffers.endBatch();
        }
    }

    private static void outline(Minecraft mc, Matrix4fc view, Vec3 camera, MultiBufferSource buffers) {
        HitResult hit = mc.hitResult;
        Entity viewer = mc.getCameraEntity();
        if (mc.options.hideGui || mc.level == null || viewer == null || !(hit instanceof BlockHitResult block)
                || hit.getType() != HitResult.Type.BLOCK || mc.player != null && mc.player.isSpectator()) {
            return;
        }
        BlockPos pos = block.getBlockPos();
        BlockState state = mc.level.getBlockState(pos);
        if (state.isAir() || !mc.level.getWorldBorder().isWithinBounds(pos)) {
            return;
        }
        VoxelShape shape = state.getShape(mc.level, pos, CollisionContext.of(viewer));
        PoseStack poses = new PoseStack();
        poses.last().pose().set(view);
        poses.last().normal().set(new Matrix3f().set(view));
        PoseStack.Pose pose = poses.last();
        var lines = buffers.getBuffer(RenderType.lines()); // the game's consumer (no import: the port would rename it)
        double ox = pos.getX() - camera.x;
        double oy = pos.getY() - camera.y;
        double oz = pos.getZ() - camera.z;
        shape.forAllEdges((x0, y0, z0, x1, y1, z1) -> {
            float dx = (float) (x1 - x0);
            float dy = (float) (y1 - y0);
            float dz = (float) (z1 - z0);
            float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (length == 0f) {
                return;
            }
            dx /= length;
            dy /= length;
            dz /= length;
            lines.vertex(pose.pose(), (float) (x0 + ox), (float) (y0 + oy), (float) (z0 + oz)).color(0f, 0f, 0f, 0.4f)
                    .normal(pose.normal(), dx, dy, dz).endVertex();
            lines.vertex(pose.pose(), (float) (x1 + ox), (float) (y1 + oy), (float) (z1 + oz)).color(0f, 0f, 0f, 0.4f)
                    .normal(pose.normal(), dx, dy, dz).endVertex();
        });
    }

    /**
     * The debug views (F3+G chunk borders and the other debug renderers, F3+B hit boxes) were drawn into the
     * picture the ray tracer replaced; drawn again the same way. Nothing to do while they are off.
     */
    private static void debugLines(Minecraft mc, Matrix4fc view, Vec3 camera, MultiBufferSource.BufferSource buffers) {
        if (mc.level == null || mc.options.hideGui) {
            return;
        }
        PoseStack poses = new PoseStack();
        poses.last().pose().set(view);
        poses.last().normal().set(new Matrix3f().set(view));
        mc.debugRenderer.render(poses, buffers, camera.x, camera.y, camera.z);
        if (!mc.getEntityRenderDispatcher().shouldRenderHitBoxes()) {
            return;
        }
        float partial = dev.comfyfluffy.caustica.legacy.LegacyGame.partialTick();
        Entity viewer = mc.getCameraEntity();
        boolean firstPerson = !mc.gameRenderer.getMainCamera().isDetached();
        var lines = buffers.getBuffer(RenderType.lines());
        int drawn = 0;
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity == viewer && firstPerson || entity.isInvisible() || drawn >= 512) {
                continue;
            }
            double x = net.minecraft.util.Mth.lerp(partial, entity.xOld, entity.getX());
            double y = net.minecraft.util.Mth.lerp(partial, entity.yOld, entity.getY());
            double z = net.minecraft.util.Mth.lerp(partial, entity.zOld, entity.getZ());
            if ((x - camera.x) * (x - camera.x) + (y - camera.y) * (y - camera.y) + (z - camera.z) * (z - camera.z) > 96 * 96) {
                continue;
            }
            drawn++;
            // As EntityRenderDispatcher.renderHitbox: the box, the eye height in red, the view direction in blue.
            var box = entity.getBoundingBox().move(x - entity.getX() - camera.x, y - entity.getY() - camera.y, z - entity.getZ() - camera.z);
            net.minecraft.client.renderer.LevelRenderer.renderLineBox(poses, lines, box, 1f, 1f, 1f, 1f);
            float eye = entity.getEyeHeight();
            net.minecraft.client.renderer.LevelRenderer.renderLineBox(poses, lines, box.minX, box.minY + eye - 0.01, box.minZ,
                    box.maxX, box.minY + eye + 0.01, box.maxZ, 1f, 0f, 0f, 1f);
            Vec3 look = entity.getViewVector(partial);
            PoseStack.Pose pose = poses.last();
            float ex = (float) (x - camera.x);
            float ey = (float) (y - camera.y + eye);
            float ez = (float) (z - camera.z);
            lines.vertex(pose.pose(), ex, ey, ez).color(0, 0, 255, 255).normal(pose.normal(), (float) look.x, (float) look.y, (float) look.z).endVertex();
            lines.vertex(pose.pose(), ex + (float) look.x * 2f, ey + (float) look.y * 2f, ez + (float) look.z * 2f).color(0, 0, 255, 255)
                    .normal(pose.normal(), (float) look.x, (float) look.y, (float) look.z).endVertex();
        }
    }

    /** As EntityRenderer.renderNameTag does it. */
    private static void nameTags(Minecraft mc, MultiBufferSource buffers) {
        if (TAGS.isEmpty()) {
            return;
        }
        var dispatcher = mc.getEntityRenderDispatcher();
        Font font = mc.font;
        float opacity = mc.options.getBackgroundOpacity(0.25f);
        int background = (int) (opacity * 255.0f) << 24;
        for (Tag tag : TAGS) {
            Entity entity = tag.entity();
            if (!ForgeHooksClient.isNameplateInRenderDistance(entity, dispatcher.distanceToSqr(entity))) {
                continue;
            }
            boolean seeThrough = !entity.isDiscrete();
            int y = "deadmau5".equals(tag.text().getString()) ? -10 : 0;
            PoseStack poses = new PoseStack();
            poses.last().pose().set(tag.pose());
            poses.translate(0.0f, entity.getNameTagOffsetY(), 0.0f);
            poses.mulPose(dispatcher.cameraOrientation());
            poses.scale(-0.025f, -0.025f, 0.025f);
            Matrix4f matrix = poses.last().pose();
            float x = -font.width(tag.text()) / 2f;
            font.drawInBatch(tag.text(), x, y, 0x20FFFFFF, false, matrix, buffers,
                    seeThrough ? Font.DisplayMode.SEE_THROUGH : Font.DisplayMode.NORMAL, background, tag.light());
            if (seeThrough) {
                font.drawInBatch(tag.text(), x, y, -1, false, matrix, buffers, Font.DisplayMode.NORMAL, 0, tag.light());
            }
        }
    }
}
