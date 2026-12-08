package dev.comfyfluffy.caustica.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import dev.comfyfluffy.caustica.forge.DirectDraws;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See DirectDraws: vertices that mods hand straight to OpenGL are read before they are uploaded. */
@Mixin(BufferUploader.class)
abstract class BufferUploaderMixin {
    @Inject(method = "drawWithShader(Lcom/mojang/blaze3d/vertex/BufferBuilder$RenderedBuffer;)V", at = @At("HEAD"),
            cancellable = true)
    private static void caustica$drawWithShader(BufferBuilder.RenderedBuffer buffer, CallbackInfo ci) {
        DirectDraws.onDraw(buffer);
        if (DirectDraws.skipCurrentStage()) {
            if (buffer != null) {
                buffer.release();
            }
            ci.cancel(); // the traced picture has this geometry; see GlWorldSkip
        }
    }

    @Inject(method = "draw(Lcom/mojang/blaze3d/vertex/BufferBuilder$RenderedBuffer;)V", at = @At("HEAD"),
            cancellable = true)
    private static void caustica$draw(BufferBuilder.RenderedBuffer buffer, CallbackInfo ci) {
        DirectDraws.onDraw(buffer);
        if (DirectDraws.skipCurrentStage()) {
            if (buffer != null) {
                buffer.release();
            }
            ci.cancel();
        }
    }
}
