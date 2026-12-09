package dev.comfyfluffy.caustica.rt.host;

//? if <26.4 {
import com.mojang.blaze3d.opengl.GlTexture;
//?}
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import dev.comfyfluffy.caustica.extvk.ExtVk;
import dev.comfyfluffy.caustica.extvk.ExtVkCore;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;

/** Caustica's own device next to Minecraft's OpenGL renderer. */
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

    /** Vulkan view of a game texture, or 0 when it is closed or of a kind that cannot be shared. */
    long imageView(GpuTextureView view) {
        //? if <26.4 {
        if (view == null || view.isClosed() || view.texture().isClosed() || !(view.texture() instanceof GlTexture texture)) {
            return 0L;
        }
        boolean plainColour = texture.getFormat().hasColorAspect() && !texture.getFormat().hasDepthAspect()
                && texture.getDepthOrLayers() == 1 && (texture.usage() & GpuTexture.USAGE_CUBEMAP_COMPATIBLE) == 0;
        if (!plainColour) {
            return 0L;
        }
        // The texture, not the view, is the identity: the game may create several views of one texture.
        return core.textureView(texture, texture.getLabel(), texture.glId(), texture.getWidth(0), texture.getHeight(0),
                texture.getMipLevels());
        //?} else {
        /*return 0L;
        *///?}
    }
}
