package dev.comfyfluffy.caustica.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import dev.comfyfluffy.caustica.streamline.StreamlineRuntime;
import org.lwjgl.PointerBuffer;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import com.mojang.blaze3d.vulkan.VulkanInstance;
import dev.comfyfluffy.caustica.CausticaMod;
import dev.comfyfluffy.caustica.rt.VulkanDiagnostics;
import java.util.Set;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * HDR Phase 3 groundwork: enable {@code VK_EXT_swapchain_colorspace} at instance creation when the platform
 * supports it. Minecraft's stock instance does not request it, so on a stock build
 * {@code vkGetPhysicalDeviceSurfaceFormatsKHR} only ever reports {@code SRGB_NONLINEAR} — no extended/HDR
 * color spaces are visible and the swapchain cannot be created in HDR10 (PQ). Adding this instance
 * extension is the prerequisite that makes HDR color spaces queryable (surfaced by the Phase 0 capability
 * log) and selectable by a later swapchain-ownership change. It is a no-op for present rendering: the
 * extension only adds color-space enum values; Minecraft still creates its swapchain with color space 0.
 *
 * <p>Gated on availability — requesting an unsupported instance extension would fail {@code vkCreateInstance}
 * and crash startup.
 */
@Mixin(VulkanInstance.class)
public abstract class VulkanInstanceMixin {
	//? if <26.4 {
	@Inject(method = "<init>(IZZ)V", at = @At("HEAD"))
	private static void caustica$initializeStreamline(int debugVerbosity, boolean wantsDebugLabels, boolean validation,
			CallbackInfo ci) {
	//?} else if <26.4.1 {
	/*@Inject(method = "<init>(Ljava/lang/String;IIZZ)V", at = @At("HEAD"))
	private static void caustica$initializeStreamline(String applicationName, int applicationVersion,
			int debugVerbosity, boolean wantsDebugLabels, boolean validation, CallbackInfo ci) {
	*///?} else {
	/*@Inject(method = "<init>(Ljava/lang/String;IIZ)V", at = @At("HEAD")) // 26.4.1 删掉了构造参数 wantsDebugLabels
	private static void caustica$initializeStreamline(String applicationName, int applicationVersion,
			int debugVerbosity, boolean validation, CallbackInfo ci) {
	*///?}
		// Streamline's manual-hooking preference must be established before the first Vulkan API call.
		StreamlineRuntime.initializeForVulkan();
	}

	@org.spongepowered.asm.mixin.injection.Redirect(
			//? if <26.4 {
			method = "<init>(IZZ)V",
			//?} else if <26.4.1 {
			/*method = "<init>(Ljava/lang/String;IIZZ)V",
			*///?} else {
			/*method = "<init>(Ljava/lang/String;IIZ)V",
			*///?}
			at = @At(value = "INVOKE",
					target = "Lorg/lwjgl/vulkan/VK12;vkCreateInstance(Lorg/lwjgl/vulkan/VkInstanceCreateInfo;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Lorg/lwjgl/PointerBuffer;)I"))
	private int caustica$createInstanceThroughStreamline(VkInstanceCreateInfo createInfo,
			VkAllocationCallbacks allocator, PointerBuffer instanceOut) {
		return StreamlineRuntime.vkCreateInstance(caustica$logInstanceLayers(createInfo), allocator, instanceOut);
	}


	private static final String SWAPCHAIN_COLORSPACE = "VK_EXT_swapchain_colorspace";

	@Shadow
	@Final
	private Set<String> enabledExtensions;

	@Inject(method = "<init>", at = @At(value = "INVOKE", target = "Ljava/util/Set;size()I"))
	//? if <26.4 {
	private void caustica$addColorSpaceExtension(int debugVerbosity, boolean wantsDebugLabels, boolean validation,
			CallbackInfo ci, @Local(ordinal = 0) Set<String> availableExtensions) {
	//?} else if <26.4.1 {
	/*private void caustica$addColorSpaceExtension(String applicationName, int applicationVersion,
			int debugVerbosity, boolean wantsDebugLabels, boolean validation,
			CallbackInfo ci, @Local(ordinal = 0) Set<String> availableExtensions) {
	*///?} else {
	/*private void caustica$addColorSpaceExtension(String applicationName, int applicationVersion,
			int debugVerbosity, boolean validation,
			CallbackInfo ci, @Local(ordinal = 0) Set<String> availableExtensions) {
	*///?}
		if (availableExtensions.contains(SWAPCHAIN_COLORSPACE)) {
			if (this.enabledExtensions.add(SWAPCHAIN_COLORSPACE)) {
				CausticaMod.LOGGER.info("Enabling instance extension {} for HDR swapchain color spaces", SWAPCHAIN_COLORSPACE);
			}
		} else {
			CausticaMod.LOGGER.warn("Instance extension {} unavailable; HDR color spaces will not be queryable on this platform", SWAPCHAIN_COLORSPACE);
		}
	}

	private VkInstanceCreateInfo caustica$logInstanceLayers(VkInstanceCreateInfo createInfo) {
		VulkanDiagnostics.logInstanceLayers(createInfo);
		return createInfo;
	}
}
