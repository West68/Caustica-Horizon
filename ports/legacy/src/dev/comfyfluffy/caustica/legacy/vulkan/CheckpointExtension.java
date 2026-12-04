package dev.comfyfluffy.caustica.legacy.vulkan;

import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.function.Supplier;

/** See {@link VulkanDevice}. */
public interface CheckpointExtension {
    enum CheckpointType { BEGIN_RENDER_PASS, END_RENDER_PASS }

    interface CheckpointStorage {
        void rotate();

        void recordCheckpoint(VkCommandBuffer cmd, CheckpointType type, Supplier<String> name);

        void close();
    }

    CheckpointStorage createStorage(VulkanDevice device, VulkanQueue queue, int count);
}
