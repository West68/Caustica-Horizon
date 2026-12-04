package dev.comfyfluffy.caustica.legacy.vulkan;

import org.lwjgl.vulkan.VkQueue;

/** See {@link VulkanDevice}. */
public final class VulkanQueue {
    public VulkanQueue(VulkanDevice device, int family, int index) {
        throw new UnsupportedOperationException("the game has no Vulkan queues here");
    }

    public VkQueue vkQueue() {
        throw new UnsupportedOperationException();
    }

    public int queueFamilyIndex() {
        throw new UnsupportedOperationException();
    }
}
