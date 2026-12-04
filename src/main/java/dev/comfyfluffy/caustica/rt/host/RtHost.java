package dev.comfyfluffy.caustica.rt.host;

import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkQueue;

/**
 * The Vulkan device the renderer runs on and the way its frames reach the screen. There are two: Minecraft's own
 * device, and Caustica's external one for when Minecraft renders with OpenGL.
 */
public interface RtHost {
    record Queue(VkQueue vkQueue, int queueFamilyIndex) {
    }

    /** Named after the methods of Minecraft's command encoder, which is what they are on its own device. */
    interface Commands {
        VkCommandBuffer allocateAndBeginTransientCommandBuffer();

        void execute(VkCommandBuffer cmd);

        void waitSemaphore(long semaphore, long value, long stages);

        void signalSemaphore(long semaphore, long value, long stages);
    }

    boolean external();

    /** Minecraft's device object, or null on the external device. */
    VulkanDevice minecraftDevice();

    VkDevice vkDevice();

    Queue graphicsQueue();

    Queue computeQueue();

    /** Lock for the graphics queue on the external device, else null. */
    Object queueLock();

    Commands commands();

    /** Prepares the frame and returns the image that receives the finished picture, in GENERAL layout. */
    long beginFrame(GpuTexture nativeColor, int width, int height);

    /** The picture has been recorded completely. */
    void pictureReady();
}
