package dev.comfyfluffy.caustica.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.comfyfluffy.caustica.forge.GlTerrain;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * See GlTerrain: while the ray tracer draws the world, Embeddium's chunk layers are not drawn by OpenGL. Only the
 * drawing is skipped; LevelRenderer.renderChunkLayer (Embeddium's overwrite) still fires the render stage events.
 * Left out of the name conversion (build.py); applied only when Embeddium is present (PresentMixinPlugin).
 */
@Pseudo
@Mixin(targets = "me.jellysquid.mods.sodium.client.render.SodiumWorldRenderer", remap = false)
abstract class GlTerrainSkipMixin {
    @Inject(method = "drawChunkLayer(Lnet/minecraft/client/renderer/RenderType;Lcom/mojang/blaze3d/vertex/PoseStack;DDD)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void caustica$skipTerrain(RenderType layer, PoseStack poses, double x, double y, double z, CallbackInfo ci) {
        if (GlTerrain.skip()) {
            ci.cancel();
        }
    }
}
