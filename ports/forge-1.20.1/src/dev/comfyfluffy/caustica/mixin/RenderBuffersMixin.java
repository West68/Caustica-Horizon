package dev.comfyfluffy.caustica.mixin;

import dev.comfyfluffy.caustica.forge.CaptureBuffers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderBuffers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** See CaptureBuffers: the shared buffer source points at the ray tracer's capture while it runs. */
@Mixin(RenderBuffers.class)
abstract class RenderBuffersMixin {
    @Inject(method = "bufferSource()Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;", at = @At("HEAD"), cancellable = true)
    private void caustica$capture(CallbackInfoReturnable<MultiBufferSource.BufferSource> cir) {
        MultiBufferSource.BufferSource capture = CaptureBuffers.active();
        if (capture != null) {
            cir.setReturnValue(capture);
        }
    }
}
