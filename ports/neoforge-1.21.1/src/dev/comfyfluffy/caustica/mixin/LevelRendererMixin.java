package dev.comfyfluffy.caustica.mixin;

import dev.comfyfluffy.caustica.neoforge.FullRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Tells the renderer which blocks changed. Light changes do not matter to it and are not reported. */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Inject(method = "blockChanged(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;I)V", at = @At("HEAD"))
    private void caustica$blockChanged(BlockGetter level, BlockPos pos, BlockState before, BlockState after, int flags, CallbackInfo ci) {
        FullRenderer.blocksChanged(pos.getX(), pos.getY(), pos.getZ(), pos.getX(), pos.getY(), pos.getZ());
    }

    @Inject(method = "setBlocksDirty(IIIIII)V", at = @At("HEAD"))
    private void caustica$blocksChanged(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, CallbackInfo ci) {
        FullRenderer.blocksChanged(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** Other dimension, other render distance, or F3+A. */
    @Inject(method = "allChanged()V", at = @At("HEAD"))
    private void caustica$allChanged(CallbackInfo ci) {
        FullRenderer.everythingChanged();
    }
}
