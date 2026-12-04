package dev.comfyfluffy.caustica.mixin;

import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.comfyfluffy.caustica.forge.DirectDraws;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.SingleQuadParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See DirectDraws.skipGlParticle: traced quad particles are not drawn a second time by OpenGL. m_5744_ = render
 * (Forge runtime name; this file is left out of the name conversion, see build.py). */
@Mixin(value = SingleQuadParticle.class, remap = false)
abstract class ParticleGlSkipMixin {
    @Inject(method = "m_5744_(Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/client/Camera;F)V", at = @At("HEAD"), cancellable = true)
    private void caustica$skipGl(VertexConsumer consumer, Camera camera, float partial, CallbackInfo ci) {
        if (DirectDraws.skipGlParticle(consumer)) {
            ci.cancel();
        }
    }
}
