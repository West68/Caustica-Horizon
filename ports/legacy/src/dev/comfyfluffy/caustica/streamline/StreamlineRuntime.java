package dev.comfyfluffy.caustica.streamline;

import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkDevice;

/** Streamline needs to own the swapchain, so it is never started here. DLSS ray reconstruction uses NGX directly. */
public final class StreamlineRuntime {
    private StreamlineRuntime() {
    }

    public static boolean initialized() {
        return false;
    }

    public static void shutdown() {
    }

    public static int vkDeviceWaitIdle(VkDevice device, String reason, boolean ignored) {
        return VK10.vkDeviceWaitIdle(device);
    }
}
