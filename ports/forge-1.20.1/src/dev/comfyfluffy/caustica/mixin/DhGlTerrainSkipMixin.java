package dev.comfyfluffy.caustica.mixin;

import dev.comfyfluffy.caustica.forge.GlTerrain;
import dev.comfyfluffy.caustica.rt.entity.RtDhLods;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Distant Horizons 3.4 draws its LOD terrain with OpenGL, under the ray traced picture that already contains the
 * same LODs (RtDhLods). Like the game's own terrain (GlTerrain), that draw is skipped while tracing. Only the draw:
 * DH keeps building, uploading its block atlas (LodRenderer, before this call) and updating its LODs.
 *
 * <p>It is skipped only while the traced picture really carries LODs: when the DH capture has no geometry yet
 * (bridge unavailable, DH still building, LODs off) cancelling this draw removed the whole far field, because
 * the ray tracer had nothing to put there either. Both class names: DH's merged jar carries a renamed copy of
 * its Forge classes.
 */
@Pseudo
@Mixin(targets = {"com.seibel.distanthorizons.common.render.openGl.GlDhTerrainRenderer",
        "com.seibel.distanthorizons.common.render.openGl.GlDhTerrainRenderer_forge"}, remap = false)
abstract class DhGlTerrainSkipMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void caustica$skipDhTerrain(CallbackInfo ci) {
        if (!GlTerrain.skip()) {
            return;
        }
        if (!RtDhLods.INSTANCE.hasPublishedGeometry()) {
            RtDhLods.INSTANCE.recordDhRasterAllowed();
            return;
        }
        RtDhLods.INSTANCE.recordDhRasterSkipped();
        ci.cancel();
    }
}
