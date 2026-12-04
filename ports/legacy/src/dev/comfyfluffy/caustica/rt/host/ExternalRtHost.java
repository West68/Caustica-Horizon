package dev.comfyfluffy.caustica.rt.host;

import dev.comfyfluffy.caustica.extvk.ExtVk;
import dev.comfyfluffy.caustica.extvk.ExtVkCore;
import dev.comfyfluffy.caustica.legacy.GpuTexture;
import dev.comfyfluffy.caustica.legacy.GpuTextureView;
import dev.comfyfluffy.caustica.legacy.vulkan.VulkanDevice;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;

/** Like the class of this name in the main source tree, with the game's older textures. */
final class ExternalRtHost implements RtHost, RtHost.Commands {
    private final ExtVkCore core;

    ExternalRtHost(ExtVkCore core) {
        this.core = core;
    }

    ExtVkCore core() {
        return core;
    }

    @Override
    public boolean external() {
        return true;
    }

    @Override
    public VulkanDevice minecraftDevice() {
        return null;
    }

    @Override
    public VkDevice vkDevice() {
        return core.vk();
    }

    @Override
    public Queue graphicsQueue() {
        return new Queue(core.graphicsQueue(), core.graphicsFamily());
    }

    @Override
    public Queue computeQueue() {
        return new Queue(core.computeQueue(), core.computeFamily());
    }

    @Override
    public Object queueLock() {
        return core.queueLock();
    }

    @Override
    public Commands commands() {
        return this;
    }

    @Override
    public long beginFrame(GpuTexture nativeColor, int width, int height) {
        try {
            ExtVk.fullFrameStarting();
            core.beginFrame(width, height);
            return core.targetImage();
        } catch (Throwable t) {
            if (core.unrecoverable()) {
                RtHosts.fail("starting a frame failed", t); // retrying would only wait again
            }
            throw t;
        }
    }

    @Override
    public void pictureReady() {
        core.pictureReady();
    }

    @Override
    public VkCommandBuffer allocateAndBeginTransientCommandBuffer() {
        return core.begin();
    }

    @Override
    public void execute(VkCommandBuffer cmd) {
        core.execute(cmd);
    }

    @Override
    public void waitSemaphore(long semaphore, long value, long stages) {
        core.waitTimeline(semaphore, value, stages);
    }

    @Override
    public void signalSemaphore(long semaphore, long value, long stages) {
        core.signalTimeline(semaphore, value, stages);
    }

    /** Vulkan view of a game texture, or 0 when there is none or the game has deleted it. */
    long imageView(GpuTextureView view) {
        if (view == null || view.texture().isClosed()) {
            return 0L;
        }
        GpuTexture t = view.texture();
        return core.textureView(t, t.label(), t.glId(), t.width(), t.height(), t.mips());
    }
}
