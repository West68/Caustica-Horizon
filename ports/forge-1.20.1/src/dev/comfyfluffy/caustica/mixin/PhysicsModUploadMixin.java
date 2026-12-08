package dev.comfyfluffy.caustica.mixin;

import dev.comfyfluffy.caustica.forge.PhysicsModCompat;
import java.nio.ByteBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Physics Mod (diebuddies) packs each flying piece's mesh into its own vertex arena and then discards the CPU copy.
 * The packed vertices are kept here, by the arena segment they went to, so the ray tracer can draw the piece
 * (PhysicsModCompat). Without Physics Mod the target is absent and nothing is applied.
 * Left out of the name conversion (build.py).
 */
@Pseudo
@Mixin(targets = "net.diebuddies.opengl.ArenaBuffer", remap = false)
abstract class PhysicsModUploadMixin {
    @Inject(method = "uploadData(Ljava/nio/ByteBuffer;)Lnet/diebuddies/opengl/ArenaBuffer$MemorySegment;",
            at = @At("RETURN"), require = 0, remap = false)
    private void caustica$keepVertices(ByteBuffer data, CallbackInfoReturnable<Object> cir) {
        PhysicsModCompat.uploaded(cir.getReturnValue(), data);
    }
}
