package dev.comfyfluffy.caustica.extvk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.function.Consumer;

import static dev.comfyfluffy.caustica.extvk.ExtVkDevice.check;

/**
 * HDR10 output for the Vulkan presenter (settings: present=vulkan, hdr=on, frame generation off). Per present
 * slot it keeps the ray tracer's PQ world image (copied in the ray tracer's own command buffer, ExtVk.hdrCopy),
 * the SDR picture right after the world was drawn (copied by OpenGL, ExtVk.hdrCaptureWorld) and the composed
 * output (extvk_hdr.comp) that is blitted into an HDR10 swapchain. Without a world this frame (menus), the whole
 * picture is shown as SDR at paper white. Owned by the presenter; render thread, except {@link #output}.
 */
final class ExtVkHdr {
    static final int COLOR_SPACE_HDR10 = 1000104008; // VK_COLOR_SPACE_HDR10_ST2084_EXT
    private static final String SHADER = "/caustica/rt/extvk_hdr.comp.spv";
    private static final int FLOAT = VK10.VK_FORMAT_R16G16B16A16_SFLOAT;

    private final ExtVkDevice device;
    private final int slots;
    private long setLayout;
    private long pool;
    private long layout;
    private long pipeline;
    private final long[] sets;
    final ExtVkShared.Image[] world;
    private final long[][] images; // [slot][0 = hdr world, 1 = output]
    private final long[][] views;
    private final long[][] memory;
    private final int[] width;
    private final int[] height;
    final boolean[] worldFresh;
    final boolean[] hdrFresh;
    /** The swapchain really is HDR10; set by the present thread. */
    volatile boolean active;

    ExtVkHdr(ExtVkDevice device, int slots) {
        this.device = device;
        this.slots = slots;
        sets = new long[slots];
        world = new ExtVkShared.Image[slots];
        images = new long[slots][2];
        views = new long[slots][2];
        memory = new long[slots][2];
        width = new int[slots];
        height = new int[slots];
        worldFresh = new boolean[slots];
        hdrFresh = new boolean[slots];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            createPipeline(stack);
        } catch (Throwable t) {
            destroy();
            throw t;
        }
    }

    private void createPipeline(MemoryStack stack) {
        LongBuffer out = stack.mallocLong(1);
        VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(4, stack);
        for (int i = 0; i < 4; i++) {
            bindings.get(i).binding(i).descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1)
                    .stageFlags(VK10.VK_SHADER_STAGE_COMPUTE_BIT);
        }
        check(VK10.vkCreateDescriptorSetLayout(device.vk(),
                VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings), null, out), "vkCreateDescriptorSetLayout(hdr)");
        setLayout = out.get(0);
        VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(1, stack);
        sizes.get(0).type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(4 * slots);
        check(VK10.vkCreateDescriptorPool(device.vk(), VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                .maxSets(slots).pPoolSizes(sizes), null, out), "vkCreateDescriptorPool(hdr)");
        pool = out.get(0);
        LongBuffer layouts = stack.mallocLong(slots);
        for (int i = 0; i < slots; i++) {
            layouts.put(i, setLayout);
        }
        LongBuffer allocated = stack.mallocLong(slots);
        check(VK10.vkAllocateDescriptorSets(device.vk(), VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                .descriptorPool(pool).pSetLayouts(layouts), allocated), "vkAllocateDescriptorSets(hdr)");
        for (int i = 0; i < slots; i++) {
            sets[i] = allocated.get(i);
        }
        VkPushConstantRange.Buffer push = VkPushConstantRange.calloc(1, stack);
        push.get(0).stageFlags(VK10.VK_SHADER_STAGE_COMPUTE_BIT).size(16);
        check(VK10.vkCreatePipelineLayout(device.vk(), VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                .pSetLayouts(stack.longs(setLayout)).pPushConstantRanges(push), null, out), "vkCreatePipelineLayout(hdr)");
        layout = out.get(0);
        byte[] code;
        try (InputStream in = ExtVkHdr.class.getResourceAsStream(SHADER)) {
            if (in == null) {
                throw new IllegalStateException("shader missing from the jar: " + SHADER);
            }
            code = in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        ByteBuffer buffer = MemoryUtil.memAlloc(code.length);
        long module;
        try {
            buffer.put(code).flip();
            check(VK10.vkCreateShaderModule(device.vk(), VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(buffer), null, out),
                    "vkCreateShaderModule(hdr)");
            module = out.get(0);
        } finally {
            MemoryUtil.memFree(buffer);
        }
        try {
            VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack);
            info.get(0).sType$Default().layout(layout);
            info.get(0).stage().sType$Default().stage(VK10.VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main"));
            check(VK10.vkCreateComputePipelines(device.vk(), VK10.VK_NULL_HANDLE, info, null, out), "vkCreateComputePipelines(hdr)");
            pipeline = out.get(0);
        } finally {
            VK10.vkDestroyShaderModule(device.vk(), module, null);
        }
    }

    /** With the slot's new colour image; {@code runNow} moves the new images to GENERAL. */
    void resize(int slot, int w, int h, ExtVkShared.Image color, Consumer<Consumer<VkCommandBuffer>> runNow) {
        free(slot);
        world[slot] = new ExtVkShared.Image(device, w, h, 1, null);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int k = 0; k < 2; k++) {
                LongBuffer out = stack.mallocLong(1);
                VkImageCreateInfo info = VkImageCreateInfo.calloc(stack).sType$Default().imageType(VK10.VK_IMAGE_TYPE_2D)
                        .format(FLOAT).mipLevels(1).arrayLayers(1).samples(VK10.VK_SAMPLE_COUNT_1_BIT)
                        .tiling(VK10.VK_IMAGE_TILING_OPTIMAL).sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE)
                        .initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED)
                        .usage(VK10.VK_IMAGE_USAGE_STORAGE_BIT | VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT);
                info.extent().set(w, h, 1);
                check(VK10.vkCreateImage(device.vk(), info, null, out), "vkCreateImage(hdr)");
                images[slot][k] = out.get(0);
                VkMemoryRequirements req = VkMemoryRequirements.calloc(stack);
                VK10.vkGetImageMemoryRequirements(device.vk(), images[slot][k], req);
                check(VK10.vkAllocateMemory(device.vk(), VkMemoryAllocateInfo.calloc(stack).sType$Default()
                        .allocationSize(req.size()).memoryTypeIndex(device.memoryType(req.memoryTypeBits(), ExtVkBuffer.DEVICE_LOCAL)),
                        null, out), "vkAllocateMemory(hdr)");
                memory[slot][k] = out.get(0);
                device.trackMemory(req.size());
                check(VK10.vkBindImageMemory(device.vk(), images[slot][k], memory[slot][k], 0), "vkBindImageMemory(hdr)");
                VkImageViewCreateInfo view = VkImageViewCreateInfo.calloc(stack).sType$Default().image(images[slot][k])
                        .viewType(VK10.VK_IMAGE_VIEW_TYPE_2D).format(FLOAT);
                view.subresourceRange().set(VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                check(VK10.vkCreateImageView(device.vk(), view, null, out), "vkCreateImageView(hdr)");
                views[slot][k] = out.get(0);
            }
            long[] bound = {color.view(), world[slot].view(), views[slot][0], views[slot][1]};
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(4, stack);
            for (int i = 0; i < 4; i++) {
                VkDescriptorImageInfo.Buffer image = VkDescriptorImageInfo.calloc(1, stack);
                image.get(0).imageView(bound[i]).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
                writes.get(i).sType$Default().dstSet(sets[slot]).dstBinding(i).descriptorCount(1)
                        .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(image);
            }
            VK10.vkUpdateDescriptorSets(device.vk(), writes, null);
        }
        width[slot] = w;
        height[slot] = h;
        long a = images[slot][0];
        long b = images[slot][1];
        long c = world[slot].handle();
        runNow.accept(cmd -> {
            ExtVkPresenter.toGeneralImage(cmd, a);
            ExtVkPresenter.toGeneralImage(cmd, b);
            ExtVkPresenter.toGeneralImage(cmd, c);
        });
        worldFresh[slot] = false;
        hdrFresh[slot] = false;
    }

    /** In the ray tracer's command buffer, after its display pass. */
    boolean copyWorld(VkCommandBuffer cmd, int slot, long source, int w, int h) {
        if (images[slot][0] == 0L || w != width[slot] || h != height[slot]) {
            return false;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ExtVkPresenter.memoryBarrierAll(stack, cmd);
            VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
            region.get(0).srcSubresource().set(VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
            region.get(0).dstSubresource().set(VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
            region.get(0).extent().set(w, h, 1);
            VK10.vkCmdCopyImage(cmd, source, VK10.VK_IMAGE_LAYOUT_GENERAL, images[slot][0], VK10.VK_IMAGE_LAYOUT_GENERAL, region);
            ExtVkPresenter.memoryBarrierAll(stack, cmd);
        }
        hdrFresh[slot] = true;
        return true;
    }

    /** In the slot's base command buffer, after OpenGL's writes are visible. */
    void compose(VkCommandBuffer cmd, int slot, float paperWhiteNits) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK10.vkCmdBindPipeline(cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            VK10.vkCmdBindDescriptorSets(cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, stack.longs(sets[slot]), null);
            ByteBuffer push = stack.malloc(16);
            push.putInt(0, width[slot]).putInt(4, height[slot]).putFloat(8, paperWhiteNits)
                    .putInt(12, worldFresh[slot] && hdrFresh[slot] ? 1 : 0);
            VK10.vkCmdPushConstants(cmd, layout, VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
            VK10.vkCmdDispatch(cmd, (width[slot] + 15) / 16, (height[slot] + 15) / 16, 1);
            ExtVkPresenter.memoryBarrierAll(stack, cmd);
        }
    }

    long output(int slot) {
        return images[slot][1];
    }

    void newFrame(int slot) {
        worldFresh[slot] = false;
        hdrFresh[slot] = false;
    }

    private void free(int slot) {
        if (world[slot] != null) {
            world[slot].destroy();
            world[slot] = null;
        }
        for (int k = 0; k < 2; k++) {
            if (views[slot][k] != 0L) {
                VK10.vkDestroyImageView(device.vk(), views[slot][k], null);
                views[slot][k] = 0L;
            }
            if (images[slot][k] != 0L) {
                VK10.vkDestroyImage(device.vk(), images[slot][k], null);
                images[slot][k] = 0L;
            }
            if (memory[slot][k] != 0L) {
                VK10.vkFreeMemory(device.vk(), memory[slot][k], null);
                memory[slot][k] = 0L;
            }
        }
    }

    /** The device must be idle. */
    void destroy() {
        for (int i = 0; i < slots; i++) {
            free(i);
        }
        if (pipeline != 0L) {
            VK10.vkDestroyPipeline(device.vk(), pipeline, null);
        }
        if (layout != 0L) {
            VK10.vkDestroyPipelineLayout(device.vk(), layout, null);
        }
        if (pool != 0L) {
            VK10.vkDestroyDescriptorPool(device.vk(), pool, null);
        }
        if (setLayout != 0L) {
            VK10.vkDestroyDescriptorSetLayout(device.vk(), setLayout, null);
        }
        pipeline = layout = pool = setLayout = 0L;
    }
}
