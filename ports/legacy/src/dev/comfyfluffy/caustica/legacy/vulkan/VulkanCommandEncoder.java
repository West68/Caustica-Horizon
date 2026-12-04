package dev.comfyfluffy.caustica.legacy.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkMemoryBarrier2;

/**
 * Only {@link #memoryBarrier} is used here. The rest belongs to frame generation and HDR output, which need the
 * game's own Vulkan device and are off; see {@link VulkanDevice}.
 */
public final class VulkanCommandEncoder {
    private VulkanCommandEncoder() {
    }

    /** All earlier memory accesses before all later ones, the same barrier as the game's newer Vulkan backend. */
    public static void memoryBarrier(VkCommandBuffer cmd, MemoryStack stack) {
        long all = KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR;
        long access = KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR;
        VkMemoryBarrier2.Buffer barrier = VkMemoryBarrier2.calloc(1, stack);
        barrier.get(0).sType$Default().srcStageMask(all).srcAccessMask(access).dstStageMask(all).dstAccessMask(access);
        KHRSynchronization2.vkCmdPipelineBarrier2KHR(cmd, VkDependencyInfo.calloc(stack).sType$Default().pMemoryBarriers(barrier));
    }

    public static VulkanCommandEncoder unavailable() {
        throw new UnsupportedOperationException("needs the game's own Vulkan device");
    }

    public VkCommandBuffer allocateAndBeginTransientCommandBuffer() {
        throw new UnsupportedOperationException();
    }

    public void execute(VkCommandBuffer cmd) {
        throw new UnsupportedOperationException();
    }

    public void waitSemaphore(long semaphore, long value, long stages) {
        throw new UnsupportedOperationException();
    }

    public void signalSemaphore(long semaphore, long value, long stages) {
        throw new UnsupportedOperationException();
    }
}
