package dev.comfyfluffy.caustica.mixin;

import dev.comfyfluffy.caustica.forge.DirectDraws;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See DirectDraws: batches flushed from the game's shared buffer source are the game's own, not a mod's draw. */
@Mixin(value = MultiBufferSource.BufferSource.class, remap = false)
abstract class BufferSourceFlushMixin {
    @Inject(method = "endBatch(Lnet/minecraft/client/renderer/RenderType;)V", at = @At("HEAD"))
    private void caustica$flushBegin(RenderType type, CallbackInfo ci) {
        DirectDraws.flushBegin((MultiBufferSource.BufferSource) (Object) this);
    }

    @Inject(method = "endBatch(Lnet/minecraft/client/renderer/RenderType;)V", at = @At("RETURN"))
    private void caustica$flushEnd(RenderType type, CallbackInfo ci) {
        DirectDraws.flushEnd((MultiBufferSource.BufferSource) (Object) this);
    }
}
