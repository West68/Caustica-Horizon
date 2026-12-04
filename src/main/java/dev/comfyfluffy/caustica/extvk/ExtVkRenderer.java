package dev.comfyfluffy.caustica.extvk;

import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkWriteDescriptorSetAccelerationStructureKHR;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import static dev.comfyfluffy.caustica.extvk.ExtVkDevice.check;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;

/**
 * Traces the scene into a shared image and copies it into the game's picture. All methods run on the game's
 * render thread with its OpenGL context current.
 *
 * <p>Per frame: OpenGL signal (from the slot's previous use) - Vulkan traces - Vulkan signal - OpenGL waits,
 * copies, signals. All of these are GPU-side; the CPU only waits when every slot is still busy.
 */
final class ExtVkRenderer {
    private static final String SHADER = "/caustica/rt/extvk_world.comp.spv";
    private static final int SLOTS = 3;
    private static final int PUSH_BYTES = 112;
    private static final long SLOT_WAIT_NANOS = 200_000_000L;
    private static final int MAX_BUSY_FRAMES = 25;
    /** Frames whose result is checked closely. */
    static final int CAREFUL_FRAMES = 120;
    private static final int MARKER_FRAMES = 3;
    private static final int MARKER = 0x336699FF;

    private static final class Slot {
        ExtVkShared.Image image;
        ExtVkShared.Semaphore vulkanDone;
        ExtVkShared.Semaphore openGlDone;
        VkCommandBuffer commands;
        long descriptorSet;
        long fence;
        boolean inFlight;        // fence belongs to a submission we have not waited for yet
        boolean openGlSignalled; // openGlDone has a signal that Vulkan has to consume
        boolean timed;
        ExtVkScene scene;        // keeps the scene alive while this slot uses it
    }

    private final ExtVkDevice device;
    private final ExtVkSettings settings;
    private final ExtVkLog log;
    private final Slot[] slots = new Slot[SLOTS];
    private final List<ExtVkScene> retired = new ArrayList<>();
    private long commandPool;
    private long setLayout;
    private long descriptorPool;
    private long pipelineLayout;
    private long pipeline;
    private long queryPool;
    private int targetFramebuffer;
    private ExtVkScene scene;
    private ExtVkScene pending;
    private boolean dropPending;
    private long frame;
    private int busyFrames;
    private int markersLeft;
    private boolean unrecoverable;

    // Statistics for the periodic log line.
    private int statFrames;
    private int statGpuSamples;
    private double statGpuMillis;
    private double statCpuMillis;
    private double statMaxCpuMillis;
    private double statWaitMillis;
    private int statSkipped;

    ExtVkRenderer(ExtVkDevice device, ExtVkSettings settings, ExtVkLog log) {
        this.device = device;
        this.settings = settings;
        this.log = log;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            log.stage("pipeline");
            createPipeline(stack);
            log.stage("frame-slots");
            createSlots(stack);
            targetFramebuffer = GL30.glGenFramebuffers();
            ExtVkGl.requireNoError("creating the target framebuffer");
            log.milestone("pipeline and " + SLOTS + " frame slots ready");
        } catch (Throwable t) {
            destroy();
            throw t;
        }
    }

    private void createPipeline(MemoryStack stack) {
        LongBuffer out = stack.mallocLong(1);
        int[] types = {VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER};
        VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(types.length, stack);
        VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(types.length, stack);
        for (int i = 0; i < types.length; i++) {
            bindings.get(i).binding(i).descriptorType(types[i]).descriptorCount(1).stageFlags(VK10.VK_SHADER_STAGE_COMPUTE_BIT);
            poolSizes.get(i).type(types[i]).descriptorCount(SLOTS);
        }
        check(VK10.vkCreateDescriptorSetLayout(device.vk(),
                VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings), null, out),
                "vkCreateDescriptorSetLayout");
        setLayout = out.get(0);
        check(VK10.vkCreateDescriptorPool(device.vk(),
                VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(SLOTS).pPoolSizes(poolSizes), null, out),
                "vkCreateDescriptorPool");
        descriptorPool = out.get(0);

        VkPushConstantRange.Buffer push = VkPushConstantRange.calloc(1, stack);
        push.get(0).stageFlags(VK10.VK_SHADER_STAGE_COMPUTE_BIT).size(PUSH_BYTES);
        check(VK10.vkCreatePipelineLayout(device.vk(), VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                .pSetLayouts(stack.longs(setLayout)).pPushConstantRanges(push), null, out), "vkCreatePipelineLayout");
        pipelineLayout = out.get(0);

        long module = createShader(stack);
        try {
            VkComputePipelineCreateInfo.Buffer info = VkComputePipelineCreateInfo.calloc(1, stack);
            info.get(0).sType$Default().layout(pipelineLayout);
            info.get(0).stage().sType$Default().stage(VK10.VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main"));
            check(VK10.vkCreateComputePipelines(device.vk(), VK10.VK_NULL_HANDLE, info, null, out), "vkCreateComputePipelines");
            pipeline = out.get(0);
        } finally {
            VK10.vkDestroyShaderModule(device.vk(), module, null);
        }

        if (device.timestamps()) {
            check(VK10.vkCreateQueryPool(device.vk(), VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                    .queryType(VK10.VK_QUERY_TYPE_TIMESTAMP).queryCount(SLOTS * 2), null, out), "vkCreateQueryPool");
            queryPool = out.get(0);
        }
    }

    private long createShader(MemoryStack stack) {
        byte[] code;
        try (InputStream in = ExtVkRenderer.class.getResourceAsStream(SHADER)) {
            if (in == null) {
                throw new IllegalStateException("shader missing from the jar: " + SHADER);
            }
            code = in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        ByteBuffer buffer = MemoryUtil.memAlloc(code.length);
        try {
            buffer.put(code).flip();
            LongBuffer out = stack.mallocLong(1);
            check(VK10.vkCreateShaderModule(device.vk(),
                    VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(buffer), null, out), "vkCreateShaderModule");
            return out.get(0);
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }

    private void createSlots(MemoryStack stack) {
        LongBuffer out = stack.mallocLong(1);
        check(VK10.vkCreateCommandPool(device.vk(), VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                .flags(VK10.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT).queueFamilyIndex(device.queueFamily()), null, out),
                "vkCreateCommandPool");
        commandPool = out.get(0);

        PointerBuffer commands = stack.mallocPointer(SLOTS);
        check(VK10.vkAllocateCommandBuffers(device.vk(), VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                .commandPool(commandPool).level(VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(SLOTS), commands),
                "vkAllocateCommandBuffers");
        LongBuffer sets = stack.mallocLong(SLOTS);
        LongBuffer layouts = stack.mallocLong(SLOTS);
        for (int i = 0; i < SLOTS; i++) {
            layouts.put(i, setLayout);
        }
        check(VK10.vkAllocateDescriptorSets(device.vk(), VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                .descriptorPool(descriptorPool).pSetLayouts(layouts), sets), "vkAllocateDescriptorSets");
        for (int i = 0; i < SLOTS; i++) {
            Slot slot = new Slot();
            slots[i] = slot;
            slot.commands = new VkCommandBuffer(commands.get(i), device.vk());
            slot.descriptorSet = sets.get(i);
            check(VK10.vkCreateFence(device.vk(), VkFenceCreateInfo.calloc(stack).sType$Default(), null, out), "vkCreateFence");
            slot.fence = out.get(0);
            slot.vulkanDone = new ExtVkShared.Semaphore(device);
            slot.openGlDone = new ExtVkShared.Semaphore(device);
        }
    }

    /** True while a new mesh would have to wait for an earlier one. */
    boolean buildingScene() {
        pollScene();
        return pending != null;
    }

    /** Must not depend on frames being drawn: a build can also finish while no world is open. */
    private void pollScene() {
        if (pending == null || !pending.pollReady()) {
            return;
        }
        ExtVkScene finished = pending;
        pending = null;
        if (dropPending) {
            dropPending = false;
            finished.destroy(); // was never drawn
            return;
        }
        if (scene != null) {
            retired.add(scene);
        }
        scene = finished;
        log.info("scene build finished: " + finished.triangles + " triangles, " + (device.allocatedBytes() >> 20) + " MiB in use");
    }

    /** Forgets the current world, including a build that is still running. */
    void clearScene() {
        if (scene != null) {
            retired.add(scene);
            scene = null;
        }
        dropPending = pending != null;
    }

    void setMesh(ExtVkMesh mesh) {
        if (pending != null) {
            throw new IllegalStateException("a scene is already being built");
        }
        long start = System.nanoTime();
        pending = new ExtVkScene(device, commandPool, mesh);
        log.info(String.format(Locale.ROOT, "scene build started: %d triangles at %d,%d,%d%s, %.1f ms on the CPU",
                pending.triangles, pending.originX, pending.originY, pending.originZ,
                mesh.truncated ? " (TRUNCATED, lower the radius)" : "", millis(start)));
    }

    /**
     * @param inverseViewProjection 16 floats, column-major, camera-relative
     * @return true when the picture was replaced
     */
    boolean render(float[] inverseViewProjection, double cameraX, double cameraY, double cameraZ,
                   int targetTexture, int targetWidth, int targetHeight) {
        long start = System.nanoTime();
        pollScene();
        if (scene == null || targetWidth <= 0 || targetHeight <= 0) {
            return false;
        }

        int index = (int) (frame % SLOTS);
        Slot slot = slots[index];
        long waitStart = System.nanoTime();
        if (!reclaim(slot, index, SLOT_WAIT_NANOS)) {
            statSkipped++;
            if (++busyFrames == 1) {
                log.warn("the GPU did not finish a frame within 200 ms; skipping frames until it does");
            }
            if (busyFrames >= MAX_BUSY_FRAMES) {
                unrecoverable = true;
                throw new IllegalStateException("the GPU stopped answering (possible deadlock between OpenGL and Vulkan)");
            }
            return false;
        }
        busyFrames = 0;
        statWaitMillis += millis(waitStart);
        releaseRetired();

        int width = Math.max(1, Math.round(targetWidth * settings.scale));
        int height = Math.max(1, Math.round(targetHeight * settings.scale));
        if (slot.image == null || slot.image.width != width || slot.image.height != height) {
            resize(slot, width, height);
        }

        boolean careful = frame < CAREFUL_FRAMES || frame % 600 == 0 || markersLeft > 0;
        boolean marker = markersLeft > 0;
        if (careful) {
            ExtVkGl.drainErrors(log, "before frame " + frame);
        }
        if (frame < SLOTS) {
            log.stage("first-frames-submit");
        }
        // From here until glSignal the two APIs depend on each other, so an error cannot be recovered from.
        unrecoverable = true;
        submit(slot, index, inverseViewProjection, cameraX, cameraY, cameraZ, marker);
        if (frame < SLOTS) {
            log.stage("first-frames-opengl");
        }
        int texture = slot.image.glTexture();
        slot.vulkanDone.glWait(texture);
        int readBack = marker ? ExtVkGl.readPixel(slot.image.glFramebuffer(), 1, 1) : 0;
        ExtVkGl.attach(targetFramebuffer, targetTexture, careful);
        ExtVkGl.blit(slot.image.glFramebuffer(), width, height, targetFramebuffer, targetWidth, targetHeight,
                settings.display == ExtVkSettings.Display.SPLIT ? 0.5f : 0.0f);
        slot.openGlDone.glSignal(texture);
        slot.openGlSignalled = true;
        unrecoverable = false;

        if (marker) {
            verifyMarker(readBack);
        }
        if (careful) {
            ExtVkGl.requireNoError("drawing frame " + frame);
        }
        frame++;
        if (frame == CAREFUL_FRAMES) {
            log.stage("running");
        }
        double cpu = millis(start);
        statFrames++;
        statCpuMillis += cpu;
        statMaxCpuMillis = Math.max(statMaxCpuMillis, cpu);
        if (statFrames >= 600) {
            logStatistics(width, height);
        }
        return true;
    }

    private void verifyMarker(int value) {
        markersLeft--;
        if (value != MARKER) {
            throw new IllegalStateException(String.format("sharing self-check failed: Vulkan wrote 0x%08X, OpenGL read 0x%08X",
                    MARKER, value));
        }
        if (markersLeft == 0) {
            log.milestone("sharing self-check passed: OpenGL reads exactly what Vulkan wrote");
        }
    }

    /** Waits for the slot's last submission. Returns false if that takes longer than {@code nanos}. */
    private boolean reclaim(Slot slot, int index, long nanos) {
        if (!slot.inFlight) {
            return true;
        }
        int result = VK10.vkWaitForFences(device.vk(), slot.fence, true, nanos);
        if (result == VK10.VK_TIMEOUT) {
            return false;
        }
        check(result, "vkWaitForFences");
        slot.inFlight = false;
        slot.scene = null;
        if (slot.timed) {
            readTimestamps(index);
        }
        return true;
    }

    private void readTimestamps(int index) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer times = stack.mallocLong(2);
            if (VK10.vkGetQueryPoolResults(device.vk(), queryPool, index * 2, 2, times, Long.BYTES,
                    VK10.VK_QUERY_RESULT_64_BIT) == VK10.VK_SUCCESS) {
                double gpu = (times.get(1) - times.get(0)) * (double) device.timestampPeriod() / 1.0e6;
                if (gpu >= 0 && gpu < 10_000) {
                    statGpuMillis += gpu;
                    statGpuSamples++;
                }
            }
        }
    }

    private void resize(Slot slot, int width, int height) {
        log.info("creating a " + width + "x" + height + " shared image");
        if (slot.image != null) {
            // Vulkan is done with this slot (its fence was waited for); make OpenGL catch up as well.
            GL11.glFinish();
            ExtVkShared.Image old = slot.image;
            slot.image = null;
            old.destroy();
        }
        ExtVkGl.drainErrors(log, "before resizing");
        slot.image = new ExtVkShared.Image(device, width, height, 1, log);
        markersLeft = MARKER_FRAMES;
    }

    private void submit(Slot slot, int index, float[] inverseViewProjection, double cameraX, double cameraY, double cameraZ,
                        boolean marker) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            writeDescriptors(stack, slot);
            VkCommandBuffer cmd = slot.commands;
            check(VK10.vkResetCommandBuffer(cmd, 0), "vkResetCommandBuffer");
            check(VK10.vkBeginCommandBuffer(cmd, VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "vkBeginCommandBuffer");
            if (queryPool != 0L) {
                VK10.vkCmdResetQueryPool(cmd, queryPool, index * 2, 2);
                VK10.vkCmdWriteTimestamp(cmd, VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queryPool, index * 2);
            }
            // The whole image is rewritten, so the old contents (and OpenGL's ownership of them) are discarded.
            imageBarrier(stack, cmd, slot.image, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                    VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK10.VK_ACCESS_SHADER_WRITE_BIT,
                    VK10.VK_IMAGE_LAYOUT_UNDEFINED, VK10.VK_QUEUE_FAMILY_IGNORED, VK10.VK_QUEUE_FAMILY_IGNORED);
            VK10.vkCmdBindPipeline(cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            VK10.vkCmdBindDescriptorSets(cmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0,
                    stack.longs(slot.descriptorSet), null);
            VK10.vkCmdPushConstants(cmd, pipelineLayout, VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0,
                    pushConstants(stack, inverseViewProjection, cameraX, cameraY, cameraZ, marker));
            VK10.vkCmdDispatch(cmd, (slot.image.width + 7) / 8, (slot.image.height + 7) / 8, 1);
            // Release the image to OpenGL.
            imageBarrier(stack, cmd, slot.image, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK10.VK_ACCESS_SHADER_WRITE_BIT,
                    VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0,
                    VK10.VK_IMAGE_LAYOUT_GENERAL, device.queueFamily(), VK11.VK_QUEUE_FAMILY_EXTERNAL);
            if (queryPool != 0L) {
                VK10.vkCmdWriteTimestamp(cmd, VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queryPool, index * 2 + 1);
            }
            check(VK10.vkEndCommandBuffer(cmd), "vkEndCommandBuffer");

            check(VK10.vkResetFences(device.vk(), slot.fence), "vkResetFences");
            VkSubmitInfo info = VkSubmitInfo.calloc(stack).sType$Default()
                    .pNext(ExtVkPresenter.latencySubmit(stack))
                    .pCommandBuffers(stack.pointers(cmd))
                    .pSignalSemaphores(stack.longs(slot.vulkanDone.handle()));
            if (slot.openGlSignalled) {
                info.waitSemaphoreCount(1)
                        .pWaitSemaphores(stack.longs(slot.openGlDone.handle()))
                        .pWaitDstStageMask(stack.ints(VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT));
            }
            check(VK10.vkQueueSubmit(device.queue(), info, slot.fence), "vkQueueSubmit");
            slot.openGlSignalled = false;
            slot.inFlight = true;
            slot.timed = queryPool != 0L;
            slot.scene = scene;
        }
    }

    private void writeDescriptors(MemoryStack stack, Slot slot) {
        VkWriteDescriptorSetAccelerationStructureKHR structure = VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack)
                .sType$Default().accelerationStructureCount(1).pAccelerationStructures(stack.longs(scene.tlas()));
        VkDescriptorImageInfo.Buffer image = VkDescriptorImageInfo.calloc(1, stack);
        image.get(0).imageView(slot.image.view()).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL);
        VkDescriptorBufferInfo.Buffer materials = VkDescriptorBufferInfo.calloc(1, stack);
        materials.get(0).buffer(scene.materialBuffer()).range(VK10.VK_WHOLE_SIZE);

        VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(3, stack);
        for (int i = 0; i < 3; i++) {
            writes.get(i).sType$Default().dstSet(slot.descriptorSet).dstBinding(i).descriptorCount(1);
        }
        writes.get(0).descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).pNext(structure.address());
        writes.get(1).descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).pImageInfo(image);
        writes.get(2).descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(materials);
        VK10.vkUpdateDescriptorSets(device.vk(), writes, null);
    }

    private ByteBuffer pushConstants(MemoryStack stack, float[] inverse, double cameraX, double cameraY, double cameraZ,
                                     boolean marker) {
        ByteBuffer data = stack.calloc(16, PUSH_BYTES);
        for (int i = 0; i < 16; i++) {
            data.putFloat(i * 4, inverse[i]);
        }
        // Subtract as doubles: far from the world origin floats are too coarse.
        data.putFloat(64, (float) (cameraX - scene.originX));
        data.putFloat(68, (float) (cameraY - scene.originY));
        data.putFloat(72, (float) (cameraZ - scene.originZ));
        // Normalised (0.4, 0.8, 0.45); a fixed sun keeps screenshots comparable.
        data.putFloat(80, 0.3997f);
        data.putFloat(84, 0.7994f);
        data.putFloat(88, 0.4497f);
        data.putInt(96, (int) frame);
        data.putInt(100, settings.aoRays);
        data.putInt(104, marker ? 1 : 0);
        return data;
    }

    private static void imageBarrier(MemoryStack stack, VkCommandBuffer cmd, ExtVkShared.Image image, int srcStage,
                                     int srcAccess, int dstStage, int dstAccess, int oldLayout, int srcFamily, int dstFamily) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default().srcAccessMask(srcAccess).dstAccessMask(dstAccess)
                .oldLayout(oldLayout).newLayout(VK10.VK_IMAGE_LAYOUT_GENERAL)
                .srcQueueFamilyIndex(srcFamily).dstQueueFamilyIndex(dstFamily).image(image.handle());
        barrier.get(0).subresourceRange().set(VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
        VK10.vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, null, null, barrier);
    }

    private void releaseRetired() {
        Iterator<ExtVkScene> iterator = retired.iterator();
        while (iterator.hasNext()) {
            ExtVkScene old = iterator.next();
            boolean used = false;
            for (Slot slot : slots) {
                used |= slot.scene == old;
            }
            if (!used) {
                iterator.remove();
                old.destroy();
            }
        }
    }

    private void logStatistics(int width, int height) {
        log.info(String.format(Locale.ROOT,
                "frames=%d size=%dx%d triangles=%d | GPU %.2f ms | CPU %.2f ms (max %.2f, of which slot wait %.2f) | skipped=%d | VRAM %d MiB",
                statFrames, width, height, scene.triangles, statGpuSamples == 0 ? -1.0 : statGpuMillis / statGpuSamples,
                statCpuMillis / statFrames, statMaxCpuMillis, statWaitMillis / statFrames, statSkipped,
                device.allocatedBytes() >> 20));
        statFrames = statGpuSamples = statSkipped = 0;
        statGpuMillis = statCpuMillis = statMaxCpuMillis = statWaitMillis = 0;
    }

    private static double millis(long since) {
        return (System.nanoTime() - since) / 1.0e6;
    }

    long frames() {
        return frame;
    }

    /**
     * Frees everything, but only once the GPU is provably finished. Returns false when it is not; the objects
     * are then left alone on purpose, because freeing memory the GPU still uses crashes the driver.
     */
    boolean shutdown() {
        if (unrecoverable) {
            log.info("GPU state is unknown; leaving the resources to the driver");
            return false;
        }
        GL11.glFinish();
        for (int i = 0; i < SLOTS; i++) {
            if (slots[i] != null && !reclaim(slots[i], i, 1_000_000_000L)) {
                log.info("slot " + i + " is still busy after one second; leaving the resources to the driver");
                return false;
            }
        }
        long deadline = System.nanoTime() + 1_000_000_000L;
        while (pending != null && pending.building()) {
            if (System.nanoTime() > deadline) {
                log.info("a scene build is still running after one second; leaving the resources to the driver");
                return false;
            }
            Thread.onSpinWait();
        }
        check(VK10.vkDeviceWaitIdle(device.vk()), "vkDeviceWaitIdle");
        destroy();
        return true;
    }

    private void destroy() {
        for (Slot slot : slots) {
            if (slot == null) {
                continue;
            }
            if (slot.image != null) {
                slot.image.destroy();
            }
            if (slot.vulkanDone != null) {
                slot.vulkanDone.destroy();
            }
            if (slot.openGlDone != null) {
                slot.openGlDone.destroy();
            }
            if (slot.fence != 0L) {
                VK10.vkDestroyFence(device.vk(), slot.fence, null);
            }
        }
        for (ExtVkScene old : retired) {
            old.destroy();
        }
        retired.clear();
        if (pending != null) {
            pending.destroy();
            pending = null;
        }
        if (scene != null) {
            scene.destroy();
            scene = null;
        }
        if (targetFramebuffer != 0) {
            GL30.glDeleteFramebuffers(targetFramebuffer);
            targetFramebuffer = 0;
        }
        if (queryPool != 0L) {
            VK10.vkDestroyQueryPool(device.vk(), queryPool, null);
        }
        if (pipeline != 0L) {
            VK10.vkDestroyPipeline(device.vk(), pipeline, null);
        }
        if (pipelineLayout != 0L) {
            VK10.vkDestroyPipelineLayout(device.vk(), pipelineLayout, null);
        }
        if (descriptorPool != 0L) {
            VK10.vkDestroyDescriptorPool(device.vk(), descriptorPool, null);
        }
        if (setLayout != 0L) {
            VK10.vkDestroyDescriptorSetLayout(device.vk(), setLayout, null);
        }
        if (commandPool != 0L) {
            VK10.vkDestroyCommandPool(device.vk(), commandPool, null);
        }
    }
}
