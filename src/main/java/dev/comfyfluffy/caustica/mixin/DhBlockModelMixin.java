package dev.comfyfluffy.caustica.mixin;
import dev.comfyfluffy.caustica.client.DhLodCapture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
/** DH 3.4 draws non-full blocks (slabs, fences, flowers) as model quads kept apart from the column faces.
 * Caustica traces them too (DhLodCapture.copyModels); should their fields be unreadable in some DH version,
 * DH is kept on its column shapes instead, so those blocks never vanish from far LODs. No such method before 3.4. */
@Pseudo
@Mixin(targets="com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderRegistry",remap=false)
public abstract class DhBlockModelMixin {
 @Inject(method="modelsDrawnAtDetailLevel",at=@At("HEAD"),cancellable=true,require=0,remap=false)
 private static void caustica$columnShapesUnlessCaptured(CallbackInfoReturnable<Boolean> cir){if(!DhLodCapture.modelsCaptured())cir.setReturnValue(false);}
}
