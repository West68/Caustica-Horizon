package dev.comfyfluffy.caustica.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import dev.comfyfluffy.caustica.client.VanillaRenderController;
import dev.comfyfluffy.caustica.rt.terrain.RtTerrain;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @org.spongepowered.asm.mixin.Unique
    private final dev.comfyfluffy.caustica.client.RasterChunkUpdates caustica$deferredChunkUpdates =
            new dev.comfyfluffy.caustica.client.RasterChunkUpdates();
	@Shadow
	@Final
	private LevelRenderState levelRenderState;
	@Shadow
	@Final
	private net.minecraft.client.renderer.RenderBuffers renderBuffers;

	@Inject(method = "render", at = @At("HEAD"), cancellable = true)
	//? if <26.3 {
	private void caustica$cancelVanillaWorld(
			GraphicsResourceAllocator resourceAllocator,
			DeltaTracker deltaTracker,
			boolean renderOutline,
			CameraRenderState cameraState,
			Matrix4fc modelViewMatrix,
			GpuBufferSlice terrainFog,
			Vector4f fogColor,
			boolean shouldRenderSky,
			CallbackInfo ci) {
	//?} else if <26.4 {
	/*// 26.3 dropped the delta tracker and view matrix parameters (and added a trailing boolean); the view matrix
	// 26.2 passed here is the camera's viewRotationMatrix.
	private void caustica$cancelVanillaWorld(
			GraphicsResourceAllocator resourceAllocator,
			boolean renderOutline,
			CameraRenderState cameraState,
			GpuBufferSlice terrainFog,
			Vector4f fogColor,
			boolean shouldRenderSky,
			boolean unused263,
			CallbackInfo ci) {
		DeltaTracker deltaTracker = net.minecraft.client.Minecraft.getInstance().getDeltaTracker();
		Matrix4fc modelViewMatrix = cameraState.viewRotationMatrix;
	*///?} else {
	/*// 26.4 dropped the fog colour and sky flag parameters; the fog colour now lives on the camera render state.
	private void caustica$cancelVanillaWorld(
			GraphicsResourceAllocator resourceAllocator,
			boolean renderOutline,
			CameraRenderState cameraState,
			GpuBufferSlice terrainFog,
			boolean unused264,
			CallbackInfo ci) {
		DeltaTracker deltaTracker = net.minecraft.client.Minecraft.getInstance().getDeltaTracker();
		Matrix4fc modelViewMatrix = cameraState.viewRotationMatrix;
		Vector4f fogColor = cameraState.fogData.color;
	*///?}
		Runnable playerCompiledSectionCallback = this.levelRenderState.playerCompiledSectionCallback;
		boolean waitingForRtPlayerSection = false;
		if (VanillaRenderController.rtRuntimeWorkRequested() && playerCompiledSectionCallback != null) {
			if (RtTerrain.isSectionReady(cameraState.blockPos)) {
				playerCompiledSectionCallback.run();
				VanillaRenderController.INSTANCE.markRtPlayerSectionReady();
			} else {
				waitingForRtPlayerSection = true;
			}
		}

		if (!VanillaRenderController.INSTANCE.shouldCancelLevelRenderer(waitingForRtPlayerSection)) {
            if (caustica$deferredChunkUpdates.replay(net.minecraft.client.Minecraft.getInstance().level,
                    levelRenderState.chunkLoadingRenderState))
                dev.comfyfluffy.caustica.CausticaMod.LOGGER.info("RT suspended: replayed deferred raster chunk visibility notifications");
			return;
		}

        caustica$deferredChunkUpdates.defer(net.minecraft.client.Minecraft.getInstance().level,
                levelRenderState.chunkLoadingRenderState);

		// Cancellation may bypass Xaero's own HEAD notification depending on mixin order.
		dev.comfyfluffy.caustica.client.XaeroRenderCompat.beforeCancelWorld(modelViewMatrix);
		dev.comfyfluffy.caustica.client.LitematicaCompat.prepare(cameraState, modelViewMatrix, terrainFog, deltaTracker);
		dev.comfyfluffy.caustica.client.RtRasterFallback.capture(cameraState, modelViewMatrix, terrainFog, fogColor, this.renderBuffers);
		VanillaRenderController.INSTANCE.markWorldSkipped();
		ci.cancel();
	}
}
