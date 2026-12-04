package dev.comfyfluffy.caustica.mixin;

import dev.comfyfluffy.caustica.extvk.ExtVkWindow;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Reflex waits at the start of each game loop iteration, before input is read. */
@Mixin(Minecraft.class)
abstract class PresentLoopMixin {
    @Inject(method = "runTick(Z)V", at = @At("HEAD"))
    private void caustica$loopStart(boolean render, CallbackInfo ci) {
        ExtVkWindow.loopStart();
    }
}
