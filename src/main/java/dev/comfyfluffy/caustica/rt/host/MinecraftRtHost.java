package dev.comfyfluffy.caustica.rt.host;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.vulkan.VulkanCommandEncoder;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.VulkanGpuTexture;
import dev.comfyfluffy.caustica.mixin.CommandEncoderAccessor;
import dev.comfyfluffy.caustica.rt.RtDeviceBringup;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;

/** Minecraft's own Vulkan device. Everything is passed straight through. */
final class MinecraftRtHost implements RtHost {
    private final VulkanDevice device;

    MinecraftRtHost(VulkanDevice device) {
        this.device = device;
    }

    private record Encoder(VulkanCommandEncoder encoder) implements Commands {
        @Override
        public VkCommandBuffer allocateAndBeginTransientCommandBuffer() {
            return encoder.allocateAndBeginTransientCommandBuffer();
        }

        @Override
        public void execute(VkCommandBuffer cmd) {
            encoder.execute(cmd);
        }

        @Override
        public void waitSemaphore(long semaphore, long value, long stages) {
            encoder.waitSemaphore(semaphore, value, stages);
        }

        @Override
        public void signalSemaphore(long semaphore, long value, long stages) {
            encoder.signalSemaphore(semaphore, value, stages);
        }
    }

    @Override
    public boolean external() {
        return false;
    }

    @Override
    public VulkanDevice minecraftDevice() {
        return device;
    }

    @Override
    public VkDevice vkDevice() {
        return device.vkDevice();
    }

    @Override
    public Queue graphicsQueue() {
        return new Queue(device.graphicsQueue().vkQueue(), device.graphicsQueue().queueFamilyIndex());
    }

    @Override
    public Queue computeQueue() {
        throw new UnsupportedOperationException("RtContext creates this queue itself, see " + RtDeviceBringup.class.getSimpleName());
    }

    @Override
    public Object queueLock() {
        return null;
    }

    @Override
    public Commands commands() {
        return new Encoder((VulkanCommandEncoder) ((CommandEncoderAccessor) RenderSystem.getDevice()
                .createCommandEncoder()).caustica$getBackend());
    }

    @Override
    public long beginFrame(GpuTexture nativeColor, int width, int height) {
        if (nativeColor instanceof VulkanGpuTexture vulkanTexture) {
            return vulkanTexture.vkImage();
        }
        throw new IllegalStateException("cannot resolve VkImage for " + nativeColor);
    }

    @Override
    public void pictureReady() {
    }
}
