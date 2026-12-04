package dev.comfyfluffy.caustica.mixin;

import dev.comfyfluffy.caustica.neoforge.FullRenderer;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

/** Before the game replaces its textures. */
@Mixin(Minecraft.class)
public abstract class MinecraftReloadMixin {
    @Inject(method = "reloadResourcePacks()Ljava/util/concurrent/CompletableFuture;", at = @At("HEAD"))
    private void caustica$reloadStarted(CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        FullRenderer.reloadStarted();
    }
}
