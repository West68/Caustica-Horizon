package dev.comfyfluffy.caustica.mixin;

import dev.comfyfluffy.caustica.forge.AnimUploads;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** See AnimUploads. SRG names (left out of the name conversion in build.py): m_118270_ = cycleAnimationFrames. */
@Mixin(TextureAtlas.class)
abstract class AnimTickMixin {
    @Inject(method = "m_118270_()V", at = @At("HEAD"), remap = false, require = 0)
    private void caustica$tickStart(CallbackInfo ci) {
        AnimUploads.tickStart();
    }

    @Inject(method = "m_118270_()V", at = @At("RETURN"), remap = false, require = 0)
    private void caustica$tickEnd(CallbackInfo ci) {
        AnimUploads.tickEnd();
    }
}
