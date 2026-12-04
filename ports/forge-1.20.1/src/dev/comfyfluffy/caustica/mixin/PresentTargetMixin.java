package dev.comfyfluffy.caustica.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import dev.comfyfluffy.caustica.forge.PresentHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The finished picture goes to the Vulkan presenter instead of the window's OpenGL buffer. */
@Mixin(RenderTarget.class)
abstract class PresentTargetMixin {
    @Inject(method = "blitToScreen(II)V", at = @At("HEAD"), cancellable = true)
    private void caustica$present(int width, int height, CallbackInfo ci) {
        if (PresentHooks.present((RenderTarget) (Object) this)) {
            ci.cancel();
        }
    }
}
