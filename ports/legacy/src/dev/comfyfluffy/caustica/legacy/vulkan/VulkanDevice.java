package dev.comfyfluffy.caustica.legacy.vulkan;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;

import java.util.function.Supplier;

/**
 * Stands in for the game's own Vulkan device, which these versions do not have. There is never an instance: the
 * shared code checks for null, or only runs on that device. It exists so that the shared code compiles unchanged.
 */
public abstract class VulkanDevice {
    private VulkanDevice() {
    }

    public interface Debug {
        void setObjectName(VkDevice device, int type, long handle, String name);

        void beginDebugGroup(VkCommandBuffer cmd, Supplier<String> name);

        void endDebugGroup(VkCommandBuffer cmd);
    }

    public interface Instance {
        Debug debug();
    }

    public abstract VkDevice vkDevice();

    public abstract long vma();

    public abstract Instance instance();

    public abstract CheckpointExtension checkpointExtension();
}
