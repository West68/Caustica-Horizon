package dev.comfyfluffy.caustica.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.comfyfluffy.caustica.forge.PhysicsModCompat;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Physics Mod draws every piece (block debris, dropped items, falling mobs) with its own OpenGL calls, which the ray
 * tracer cannot see. Right before it sets up one piece's matrix, the piece is handed to the ray tracer with that same
 * matrix (currentPose: camera rotation x piece transform x scale). The game's own drawing is unchanged.
 * Left out of the name conversion (build.py).
 */
@Pseudo
@Mixin(targets = "net.diebuddies.render.MainRenderer", remap = false)
abstract class PhysicsModRenderMixin {
    @Shadow(remap = false)
    private Matrix4f currentPose;

    @Inject(method = "render(Lnet/diebuddies/physics/PhysicsWorld;Lnet/minecraft/client/multiplayer/ClientLevel;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/phys/Vec3;DDDLnet/diebuddies/physics/IRigidBody;Lnet/diebuddies/physics/PhysicsEntity;Z)V",
            at = @At(value = "INVOKE", target = "Lnet/diebuddies/render/MainRenderer;setupModelViewMatrix(Lnet/minecraft/client/renderer/ShaderInstance;Lorg/joml/Matrix4f;Lorg/joml/Matrix3f;Z)V", remap = false),
            require = 0, remap = false)
    private void caustica$tracePiece(@Coerce Object world, ClientLevel level, PoseStack poses, Vec3 camera, double x, double y, double z,
                                     @Coerce Object body, @Coerce Object entity, boolean fadingPass, CallbackInfo ci) {
        // A fading piece returns early on the first pass and is drawn by the second (fadingPass): one call either way.
        PhysicsModCompat.piece(entity, currentPose);
    }
}
