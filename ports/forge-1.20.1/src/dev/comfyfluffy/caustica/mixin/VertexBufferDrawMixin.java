package dev.comfyfluffy.caustica.mixin;

import com.mojang.blaze3d.vertex.VertexBuffer;
import dev.comfyfluffy.caustica.forge.DirectDraws;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Only for the log (DirectDraws.onVertexBuffer): mods drawing their own vertex buffers in a world stage. */
@Mixin(VertexBuffer.class)
abstract class VertexBufferDrawMixin {
    @Inject(method = "drawWithShader(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;Lnet/minecraft/client/renderer/ShaderInstance;)V", at = @At("HEAD"))
    private void caustica$draw(Matrix4f modelView, Matrix4f projection, ShaderInstance shader, CallbackInfo ci) {
        DirectDraws.onVertexBuffer();
    }
}
