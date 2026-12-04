package dev.comfyfluffy.caustica.extvk;

import org.lwjgl.vulkan.VK10;

/** A failed Vulkan call, with the result spelled out for the log. */
final class ExtVkException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final int result;

    ExtVkException(String what, int result) {
        super(what + " failed: " + name(result));
        this.result = result;
    }

    boolean deviceLost() {
        return result == VK10.VK_ERROR_DEVICE_LOST;
    }

    private static String name(int result) {
        return switch (result) {
            case VK10.VK_NOT_READY -> "NOT_READY";
            case VK10.VK_TIMEOUT -> "TIMEOUT";
            case VK10.VK_ERROR_OUT_OF_HOST_MEMORY -> "OUT_OF_HOST_MEMORY";
            case VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY -> "OUT_OF_DEVICE_MEMORY (not enough VRAM)";
            case VK10.VK_ERROR_INITIALIZATION_FAILED -> "INITIALIZATION_FAILED";
            case VK10.VK_ERROR_DEVICE_LOST -> "DEVICE_LOST (the GPU driver reset)";
            case VK10.VK_ERROR_LAYER_NOT_PRESENT -> "LAYER_NOT_PRESENT";
            case VK10.VK_ERROR_EXTENSION_NOT_PRESENT -> "EXTENSION_NOT_PRESENT";
            case VK10.VK_ERROR_FEATURE_NOT_PRESENT -> "FEATURE_NOT_PRESENT";
            case VK10.VK_ERROR_INCOMPATIBLE_DRIVER -> "INCOMPATIBLE_DRIVER";
            case VK10.VK_ERROR_TOO_MANY_OBJECTS -> "TOO_MANY_OBJECTS";
            case VK10.VK_ERROR_FORMAT_NOT_SUPPORTED -> "FORMAT_NOT_SUPPORTED";
            case -1000072003 -> "INVALID_EXTERNAL_HANDLE";
            default -> "VkResult " + result;
        } + " [" + result + "]";
    }
}
