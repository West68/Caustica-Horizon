package dev.comfyfluffy.caustica.extvk;

import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.AMDBufferMarker;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandBufferSubmitInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSemaphoreSubmitInfo;
import org.lwjgl.vulkan.VkSubmitInfo2;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static dev.comfyfluffy.caustica.extvk.ExtVkDevice.check;

/**
 * Runs the full renderer on the external device. It stands in for the parts of the game's own Vulkan backend
 * that the renderer uses: command buffers, frame submission, textures and the picture to draw into.
 *
 * <p>One frame, all on the render thread:
 * <pre>
 *   beginFrame   wait until this slot's previous frame is off the GPU, provide the shared picture
 *   begin/execute  the renderer records its passes; nothing is submitted yet
 *   endFrame     OpenGL copies textures and signals; Vulkan waits, renders and signals; OpenGL waits and
 *                copies the picture into the game's
 * </pre>
 * OpenGL and Vulkan thus strictly alternate, and neither touches a shared image while the other uses it.
 */
public final class ExtVkCore {
    /** What the device offers beyond the mandatory features. */
    public record Features(String invocationReorder, boolean opacityMicromaps, boolean wideLines, float maxLineWidth,
                           int overlaySamples, boolean memoryBudget, boolean deviceFault, int vendorId, int driverVersion,
                           String deviceName) {
    }

    private static final int SLOTS = 3;
    private static final int MARKERS = 256;
    /** A slow frame (shader compilation, a large upload) is fine, a deadlock is not. */
    private static final long FRAME_TIMEOUT_NANOS = 8_000_000_000L;
    private static final int CAREFUL_FRAMES = 120;
    /** Shown frames whose picture is sampled for the log. Each check stalls once. */
    private static final long[] PICTURE_CHECKS = {1, 30, 120, 600, 1800};

    private static final class Slot {
        long pool;
        final List<VkCommandBuffer> buffers = new ArrayList<>();
        int used;
        long fence;
        boolean inFlight;
        ExtVkShared.Semaphore vulkanDone;
        ExtVkShared.Semaphore openGlDone;
        ExtVkShared.Image target;
        ExtVkShared.Image depth;
        boolean depthWritten;
        final String[] markerNames = new String[MARKERS];
        int markers;
        long frame;
    }

    private final ExtVkDevice device;
    private final ExtVkLog log;
    private final ExtVkMonitor monitor;
    private final ExtVkTextures textures;
    private final Object queueLock = new Object();
    private final Slot[] slots = new Slot[SLOTS];
    private final List<VkCommandBuffer> pending = new ArrayList<>();
    private final List<long[]> waits = new ArrayList<>();
    private final List<long[]> signals = new ArrayList<>();
    private final List<Integer> writtenTextures = new ArrayList<>();
    private long oneShotPool;
    private int targetFramebuffer;
    private ExtVkBuffer markerBuffer;
    private Slot current;
    private int currentIndex;
    private long frame;
    private long shown;
    private boolean pictureReady;
    private boolean unrecoverable;

    ExtVkCore(ExtVkDevice device, ExtVkSettings settings, ExtVkLog log, ExtVkMonitor monitor) {
        this.device = device;
        this.log = log;
        this.monitor = monitor;
        ExtVkTextures created = null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            log.stage("frame-slots");
            oneShotPool = createPool(stack, VK10.VK_COMMAND_POOL_CREATE_TRANSIENT_BIT);
            LongBuffer out = stack.mallocLong(1);
            for (int i = 0; i < SLOTS; i++) {
                Slot slot = new Slot();
                slots[i] = slot;
                slot.pool = createPool(stack, VK10.VK_COMMAND_POOL_CREATE_TRANSIENT_BIT);
                check(VK10.vkCreateFence(device.vk(), VkFenceCreateInfo.calloc(stack).sType$Default(), null, out), "vkCreateFence(frame)");
                slot.fence = out.get(0);
                slot.vulkanDone = new ExtVkShared.Semaphore(device);
                slot.openGlDone = new ExtVkShared.Semaphore(device);
            }
            if (device.bufferMarkers()) {
                markerBuffer = new ExtVkBuffer(device, (long) SLOTS * MARKERS * Integer.BYTES,
                        VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT, ExtVkBuffer.HOST, "GPU progress");
                MemoryUtil.memSet(markerBuffer.mapped(), 0, (long) SLOTS * MARKERS * Integer.BYTES);
            }
            targetFramebuffer = GL30.glGenFramebuffers();
            created = new ExtVkTextures(device, log, monitor, !settings.disabled("animated-textures"));
            log.stage("sharing-self-test");
            selfTest();
            log.milestone("sharing self-test passed in both directions");
            monitor.ok(ExtVkMonitor.Module.SYNC);
        } catch (Throwable t) {
            if (unrecoverable) {
                device.abandon();
            } else {
                if (created != null) {
                    created.destroy();
                }
                destroyObjects();
            }
            throw t;
        }
        textures = created;
        monitor.gpuProgress(this::progress);
        monitor.gauge("gpu progress", this::progress);
        monitor.gauge("shared memory", () -> (device.allocatedBytes() >> 20) + " MiB (pictures, textures; the renderer's own memory is extra)");
    }

    private long createPool(MemoryStack stack, int flags) {
        LongBuffer out = stack.mallocLong(1);
        check(VK10.vkCreateCommandPool(device.vk(), VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                .flags(flags).queueFamilyIndex(device.queueFamily()), null, out), "vkCreateCommandPool");
        return out.get(0);
    }

    // ---- What the renderer needs to know about the device ----

    public VkDevice vk() {
        return device.vk();
    }

    public VkQueue graphicsQueue() {
        return device.queue();
    }

    public int graphicsFamily() {
        return device.queueFamily();
    }

    public VkQueue computeQueue() {
        return device.computeQueue();
    }

    public int computeFamily() {
        return device.computeFamily();
    }

    public Features features() {
        return device.features();
    }

    /** Held while submitting to the graphics queue or waiting for the device to become idle. */
    public Object queueLock() {
        return queueLock;
    }

    // ---- Frame ----

    public boolean inFrame() {
        return current != null;
    }

    /** Starts a frame of the given size. Throws when the GPU does not finish its earlier work in time. */
    public void beginFrame(int width, int height) {
        if (current != null) {
            abandonFrame("the previous frame was never finished");
        }
        monitor.frameBegin();
        monitor.step(ExtVkMonitor.Module.SYNC, "waiting for the GPU to finish an earlier frame");
        int index = (int) (frame % SLOTS);
        Slot slot = slots[index];
        if (!reclaim(slot, FRAME_TIMEOUT_NANOS)) {
            unrecoverable = true;
            throw new IllegalStateException("the GPU did not finish frame " + slot.frame + " within 8 seconds; GPU progress: " + progress());
        }
        check(VK10.vkResetCommandPool(device.vk(), slot.pool, 0), "vkResetCommandPool");
        slot.used = 0;
        slot.markers = 0;
        slot.frame = frame;
        if (markerBuffer != null) {
            MemoryUtil.memSet(markerBuffer.mapped() + markerOffset(index, 0), 0, (long) MARKERS * Integer.BYTES);
        }
        if (slot.target == null || slot.target.width != width || slot.target.height != height) {
            monitor.step(ExtVkMonitor.Module.HANDOFF, "creating the shared picture");
            if (slot.target != null) {
                GL11.glFinish(); // Vulkan is done with this slot; make OpenGL let go of the old picture too
                ExtVkShared.Image old = slot.target;
                slot.target = null;
                old.destroy();
            }
            ExtVkGl.drainErrors(log, "before creating the shared picture");
            slot.target = new ExtVkShared.Image(device, width, height, 1, log);
            initialise(List.of(slot.target));
        }
        pending.clear();
        waits.clear();
        signals.clear();
        pictureReady = false;
        slot.depthWritten = false;
        shownDepth = null;
        currentIndex = index;
        current = slot;
    }

    /** The picture the renderer draws into; bottom row first, like the game's. Layout: GENERAL. */
    public long targetImage() {
        return requireFrame().target.handle();
    }

    public long targetView() {
        return requireFrame().target.view();
    }

    private ExtVkShared.Image shownDepth;

    /**
     * A copy of the ray tracer's depth for OpenGL, bottom row first, RGBA16F with the depth in alpha. The frame's
     * commands write it; OpenGL may read it after {@link #endFrame} through {@link #depthTexture}. Layout: GENERAL.
     */
    public long depthImage(int width, int height) {
        Slot slot = requireFrame();
        if (slot.depth == null || slot.depth.width != width || slot.depth.height != height) {
            monitor.step(ExtVkMonitor.Module.HANDOFF, "creating the shared depth picture");
            if (slot.depth != null) {
                GL11.glFinish(); // OpenGL may still read the old one from this slot's last frame
                ExtVkShared.Image old = slot.depth;
                slot.depth = null;
                old.destroy();
            }
            ExtVkGl.drainErrors(log, "before creating the shared depth picture");
            slot.depth = new ExtVkShared.Image(device, width, height, 1, VK10.VK_FORMAT_R16G16B16A16_SFLOAT,
                    org.lwjgl.opengl.GL30.GL_RGBA16F, log);
            initialise(List.of(slot.depth));
            log.info("shared depth picture " + width + "x" + height + " for frame slot " + currentIndex);
        }
        slot.depthWritten = true;
        return slot.depth.handle();
    }

    /** OpenGL name of the depth written by the frame just shown, or 0. Valid until the next frame starts. */
    public int depthTexture() {
        return shownDepth == null ? 0 : shownDepth.glTexture();
    }

    public int depthWidth() {
        return shownDepth == null ? 0 : shownDepth.width;
    }

    public int depthHeight() {
        return shownDepth == null ? 0 : shownDepth.height;
    }

    /** A command buffer in the recording state. It lives until this slot is used again. */
    public VkCommandBuffer begin() {
        Slot slot = requireFrame();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (slot.used == slot.buffers.size()) {
                PointerBuffer out = stack.mallocPointer(1);
                check(VK10.vkAllocateCommandBuffers(device.vk(), VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                        .commandPool(slot.pool).level(VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1), out),
                        "vkAllocateCommandBuffers(frame)");
                slot.buffers.add(new VkCommandBuffer(out.get(0), device.vk()));
            }
            VkCommandBuffer cmd = slot.buffers.get(slot.used++);
            check(VK10.vkBeginCommandBuffer(cmd, VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "vkBeginCommandBuffer(frame)");
            return cmd;
        }
    }

    /** Queues a finished command buffer for this frame's submission, in call order. */
    public void execute(VkCommandBuffer cmd) {
        requireFrame();
        pending.add(cmd);
    }

    public void waitTimeline(long semaphore, long value, long stages) {
        requireFrame();
        waits.add(new long[]{semaphore, value, stages});
    }

    public void signalTimeline(long semaphore, long value, long stages) {
        requireFrame();
        signals.add(new long[]{semaphore, value, stages});
    }

    /** The recorded commands produce a complete picture, so it may be shown. */
    public void pictureReady() {
        requireFrame();
        pictureReady = true;
    }

    private Slot requireFrame() {
        if (current == null) {
            throw new IllegalStateException("no external Vulkan frame is open");
        }
        return current;
    }

    /**
     * Submits the frame and shows it.
     *
     * @param newTick       true once per game tick, when animated textures may have changed
     * @param closedByGame  tells whether the game has closed the given texture object
     */
    public void endFrame(int glTexture, int width, int height, boolean newTick, Predicate<Object> closedByGame) {
        Slot slot = requireFrame();
        boolean show = pictureReady;
        boolean careful = frame < CAREFUL_FRAMES || frame % 600 == 0;
        if (careful) {
            ExtVkGl.drainErrors(log, "before frame " + frame);
        }

        monitor.step(ExtVkMonitor.Module.TEXTURES, "preparing new shared textures");
        List<ExtVkShared.Image> fresh = textures.takeUninitialised();
        if (!fresh.isEmpty()) {
            initialise(fresh);
        }
        monitor.step(ExtVkMonitor.Module.TEXTURES, "copying textures");
        writtenTextures.clear();
        textures.refresh(frame, newTick, writtenTextures, closedByGame);
        if (careful) {
            // A texture that was not copied looks wrong, but does not endanger the frame.
            int error = GL11.glGetError();
            if (error != GL11.GL_NO_ERROR) {
                monitor.error(ExtVkMonitor.Module.TEXTURES, "OpenGL error 0x" + Integer.toHexString(error)
                        + " while copying textures", null);
            }
        }
        ExtVkTextures.Check check = textures.takeCheck(closedByGame);
        if (check != null) {
            monitor.step(ExtVkMonitor.Module.TEXTURES, "comparing a shared texture");
            compare(check);
        }
        monitor.ok(ExtVkMonitor.Module.TEXTURES);

        // From the first signal to the last wait both APIs depend on each other; a failure in between is final.
        unrecoverable = true;
        monitor.step(ExtVkMonitor.Module.SYNC, "OpenGL signals Vulkan");
        if (slot.depthWritten) {
            writtenTextures.add(slot.depth.glTexture());
        }
        slot.openGlDone.glSignal(writtenTextures);
        monitor.step(ExtVkMonitor.Module.SYNC, "submitting the frame to Vulkan");
        submit(slot);
        monitor.step(ExtVkMonitor.Module.SYNC, "OpenGL waits for Vulkan");
        if (slot.depthWritten) {
            slot.vulkanDone.glWait(slot.target.glTexture(), slot.depth.glTexture());
        } else {
            slot.vulkanDone.glWait(slot.target.glTexture());
        }
        shownDepth = show && slot.depthWritten ? slot.depth : null;
        if (show) {
            monitor.step(ExtVkMonitor.Module.HANDOFF, "copying the picture into the game");
            ExtVkGl.attach(targetFramebuffer, glTexture, careful);
            ExtVkGl.copy(slot.target.glFramebuffer(), slot.target.width, slot.target.height, targetFramebuffer, width, height);
        }
        unrecoverable = false;
        if (show && shown++ < PICTURE_CHECKS[PICTURE_CHECKS.length - 1]) {
            checkPicture(slot, width, height);
        }
        if (careful) {
            ExtVkGl.requireNoError("showing frame " + frame);
        }
        monitor.ok(ExtVkMonitor.Module.SYNC);
        if (show) {
            monitor.ok(ExtVkMonitor.Module.HANDOFF);
        }
        if (frame % 60 == 0) {
            textures.sweep(frame, closedByGame);
        }
        current = null;
        frame++;
        monitor.frameEnd();
    }

    /**
     * Tells "the ray tracer drew nothing" from "the picture did not reach the game". Submitted commands alone say
     * nothing about either. Never fatal: a dark cave is black, too.
     */
    private void checkPicture(Slot slot, int width, int height) {
        boolean due = false;
        for (long check : PICTURE_CHECKS) {
            due |= shown == check;
        }
        if (!due) {
            return;
        }
        monitor.step(ExtVkMonitor.Module.HANDOFF, "checking the picture");
        int columns = 8;
        int rows = 5;
        int black = 0;
        int equalToFirst = 0;
        int arrived = 0;
        int first = 0;
        long sum = 0;
        boolean sameSize = slot.target.width == width && slot.target.height == height;
        StringBuilder samples = new StringBuilder();
        for (int i = 0; i < columns * rows; i++) {
            int x = (2 * (i % columns) + 1) * slot.target.width / (2 * columns);
            int y = (2 * (i / columns) + 1) * slot.target.height / (2 * rows);
            int rgba = ExtVkGl.readPixel(slot.target.glFramebuffer(), x, y);
            int rgb = rgba >>> 8;
            first = i == 0 ? rgb : first;
            black += rgb == 0 ? 1 : 0;
            equalToFirst += rgb == first ? 1 : 0;
            sum += (rgb >> 16) + (rgb >> 8 & 255) + (rgb & 255);
            if (sameSize && ExtVkGl.readPixel(targetFramebuffer, x, y) >>> 8 == rgb) {
                arrived++;
            }
            if (i % 9 == 0) {
                samples.append(String.format(" %06X", rgb));
            }
        }
        int points = columns * rows;
        log.milestone("picture check at shown frame " + shown + ": " + points + " samples, " + black + " black, " + equalToFirst
                + " equal to the first, average brightness " + sum / (3 * points) + "/255, "
                + (sameSize ? arrived + " arrived in the game" : "sizes differ (" + slot.target.width + "x" + slot.target.height
                + " and " + width + "x" + height + "), arrival not compared") + ", examples (bottom row first):" + samples);
        if (black == points) {
            monitor.error(ExtVkMonitor.Module.DISPLAY, "every sample of the ray-traced picture is black; normal only in complete darkness", null);
        } else if (equalToFirst == points) {
            monitor.error(ExtVkMonitor.Module.DISPLAY, "every sample of the ray-traced picture has the same colour", null);
        }
        if (sameSize && arrived < points) {
            monitor.error(ExtVkMonitor.Module.HANDOFF, "only " + arrived + " of " + points + " samples reached the game's picture", null);
        }
    }

    /** Drops what was recorded. Only valid before {@link #endFrame} has started submitting. */
    public void abandonFrame(String reason) {
        if (current == null) {
            return;
        }
        log.info("frame " + frame + " dropped: " + reason);
        pending.clear();
        waits.clear();
        signals.clear();
        current = null;
        monitor.frameEnd();
    }

    public long frames() {
        return frame;
    }

    private void submit(Slot slot) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long all = KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR;
            VkSemaphoreSubmitInfo.Buffer waitInfos = VkSemaphoreSubmitInfo.calloc(waits.size() + 1, stack);
            waitInfos.get(0).sType$Default().semaphore(slot.openGlDone.handle()).stageMask(all);
            for (int i = 0; i < waits.size(); i++) {
                long[] w = waits.get(i);
                waitInfos.get(i + 1).sType$Default().semaphore(w[0]).value(w[1]).stageMask(w[2]);
            }
            VkSemaphoreSubmitInfo.Buffer signalInfos = VkSemaphoreSubmitInfo.calloc(signals.size() + 1, stack);
            signalInfos.get(0).sType$Default().semaphore(slot.vulkanDone.handle()).stageMask(all);
            for (int i = 0; i < signals.size(); i++) {
                long[] s = signals.get(i);
                signalInfos.get(i + 1).sType$Default().semaphore(s[0]).value(s[1]).stageMask(s[2]);
            }
            // The first buffer makes what OpenGL wrote visible to every later stage, the last one the opposite.
            VkCommandBuffer first = begin();
            fullBarrier(stack, first);
            check(VK10.vkEndCommandBuffer(first), "vkEndCommandBuffer(prologue)");
            VkCommandBuffer last = begin();
            fullBarrier(stack, last);
            check(VK10.vkEndCommandBuffer(last), "vkEndCommandBuffer(epilogue)");
            VkCommandBufferSubmitInfo.Buffer commands = VkCommandBufferSubmitInfo.calloc(pending.size() + 2, stack);
            commands.get(0).sType$Default().commandBuffer(first);
            for (int i = 0; i < pending.size(); i++) {
                commands.get(i + 1).sType$Default().commandBuffer(pending.get(i));
            }
            commands.get(pending.size() + 1).sType$Default().commandBuffer(last);

            check(VK10.vkResetFences(device.vk(), slot.fence), "vkResetFences(frame)");
            VkSubmitInfo2.Buffer info = VkSubmitInfo2.calloc(1, stack).sType$Default()
                    .pWaitSemaphoreInfos(waitInfos).pCommandBufferInfos(commands).pSignalSemaphoreInfos(signalInfos)
                    .pNext(ExtVkPresenter.latencySubmit(stack));
            synchronized (queueLock) {
                check(KHRSynchronization2.vkQueueSubmit2KHR(device.queue(), info, slot.fence), "vkQueueSubmit2KHR(frame)");
            }
            slot.inFlight = true;
        }
    }

    private static void fullBarrier(MemoryStack stack, VkCommandBuffer cmd) {
        VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default()
                .srcAccessMask(VK10.VK_ACCESS_MEMORY_WRITE_BIT)
                .dstAccessMask(VK10.VK_ACCESS_MEMORY_READ_BIT | VK10.VK_ACCESS_MEMORY_WRITE_BIT);
        VK10.vkCmdPipelineBarrier(cmd, VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                0, barrier, null, null);
    }

    private boolean reclaim(Slot slot, long nanos) {
        if (!slot.inFlight) {
            return true;
        }
        int result = VK10.vkWaitForFences(device.vk(), slot.fence, true, nanos);
        if (result == VK10.VK_TIMEOUT) {
            return false;
        }
        check(result, "vkWaitForFences(frame " + slot.frame + ")");
        slot.inFlight = false;
        return true;
    }

    // ---- Textures ----

    /** The Vulkan view of a game texture, or 0 if it cannot be shared. {@code source} identifies the texture. */
    public long textureView(Object source, String label, int glTexture, int width, int height, int mips) {
        return textures.view(source, label, glTexture, width, height, mips, frame);
    }

    // ---- Work outside of frames ----

    private void submitAndWait(MemoryStack stack, Consumer<VkCommandBuffer> record, String what, long waitFor, long signal) {
        PointerBuffer out = stack.mallocPointer(1);
        check(VK10.vkAllocateCommandBuffers(device.vk(), VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                .commandPool(oneShotPool).level(VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1), out),
                "vkAllocateCommandBuffers(" + what + ")");
        VkCommandBuffer cmd = new VkCommandBuffer(out.get(0), device.vk());
        LongBuffer fence = stack.mallocLong(1);
        check(VK10.vkBeginCommandBuffer(cmd, VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                .flags(VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "vkBeginCommandBuffer(" + what + ")");
        record.accept(cmd);
        check(VK10.vkEndCommandBuffer(cmd), "vkEndCommandBuffer(" + what + ")");
        check(VK10.vkCreateFence(device.vk(), VkFenceCreateInfo.calloc(stack).sType$Default(), null, fence), "vkCreateFence(" + what + ")");
        long all = KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR;
        VkCommandBufferSubmitInfo.Buffer commands = VkCommandBufferSubmitInfo.calloc(1, stack);
        commands.get(0).sType$Default().commandBuffer(cmd);
        VkSubmitInfo2.Buffer info = VkSubmitInfo2.calloc(1, stack).sType$Default().pCommandBufferInfos(commands);
        if (waitFor != 0L) {
            VkSemaphoreSubmitInfo.Buffer w = VkSemaphoreSubmitInfo.calloc(1, stack);
            w.get(0).sType$Default().semaphore(waitFor).stageMask(all);
            info.pWaitSemaphoreInfos(w);
        }
        if (signal != 0L) {
            VkSemaphoreSubmitInfo.Buffer s = VkSemaphoreSubmitInfo.calloc(1, stack);
            s.get(0).sType$Default().semaphore(signal).stageMask(all);
            info.pSignalSemaphoreInfos(s);
        }
        synchronized (queueLock) {
            check(KHRSynchronization2.vkQueueSubmit2KHR(device.queue(), info, fence.get(0)), "vkQueueSubmit2KHR(" + what + ")");
        }
        int result = VK10.vkWaitForFences(device.vk(), fence, true, FRAME_TIMEOUT_NANOS);
        if (result != VK10.VK_SUCCESS) {
            unrecoverable = true; // the GPU may still use the command buffer and fence
        }
        check(result, what);
        VK10.vkDestroyFence(device.vk(), fence.get(0), null);
        VK10.vkFreeCommandBuffers(device.vk(), oneShotPool, cmd);
    }

    /** Brings new shared images into the GENERAL layout. Doing this later would discard what OpenGL wrote. */
    private void initialise(List<ExtVkShared.Image> images) {
        // In batches: hundreds of textures can appear at once, more than the memory stack could describe.
        for (int from = 0; from < images.size(); from += 64) {
            List<ExtVkShared.Image> batch = images.subList(from, Math.min(images.size(), from + 64));
            try (MemoryStack stack = MemoryStack.stackPush()) {
                submitAndWait(stack, cmd -> {
                    for (ExtVkShared.Image image : batch) {
                        toGeneral(cmd, image);
                    }
                }, "preparing shared images", 0L, 0L);
            }
        }
    }

    private static void toGeneral(VkCommandBuffer cmd, ExtVkShared.Image image) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType$Default()
                    .dstAccessMask(VK10.VK_ACCESS_MEMORY_READ_BIT | VK10.VK_ACCESS_MEMORY_WRITE_BIT)
                    .oldLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK10.VK_IMAGE_LAYOUT_GENERAL)
                    .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(image.handle());
            barrier.get(0).subresourceRange().set(VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, image.mips, 0, 1);
            VK10.vkCmdPipelineBarrier(cmd, VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                    0, null, null, barrier);
        }
    }

    /** Vulkan writes and OpenGL reads, then the other way round. Runs once, before anything depends on it. */
    private void selfTest() {
        ExtVkShared.Image image = null;
        ExtVkBuffer readback = null;
        Slot slot = slots[0];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            image = new ExtVkShared.Image(device, 64, 64, 1, log);
            readback = new ExtVkBuffer(device, 4, VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT, ExtVkBuffer.HOST, "self-test");
            initialise(List.of(image));
            ExtVkShared.Image target = image;
            long buffer = readback.handle();

            submitAndWait(stack, cmd -> {
                VkClearColorValue color = VkClearColorValue.calloc(stack);
                color.float32(0, 51 / 255f).float32(1, 102 / 255f).float32(2, 153 / 255f).float32(3, 1f);
                VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack);
                range.set(VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                VK10.vkCmdClearColorImage(cmd, target.handle(), VK10.VK_IMAGE_LAYOUT_GENERAL, color, range);
                fullBarrier(stack, cmd);
            }, "self-test clear", 0L, slot.vulkanDone.handle());
            slot.vulkanDone.glWait(image.glTexture());
            expect("Vulkan to OpenGL", 0x336699FF, ExtVkGl.readPixel(image.glFramebuffer(), 5, 5));

            ExtVkGl.clear(image.glFramebuffer(), 204 / 255f, 34 / 255f, 119 / 255f, 1f);
            slot.openGlDone.glSignal(List.of(image.glTexture()));
            submitAndWait(stack, cmd -> {
                fullBarrier(stack, cmd);
                copyPixel(cmd, target.handle(), buffer, 0, 5, 5);
            }, "self-test readback", slot.openGlDone.handle(), 0L);
            expect("OpenGL to Vulkan", 0xCC2277FF, pixelAt(readback, 0));
            ExtVkGl.requireNoError("the sharing self-test");
        } finally {
            if (!unrecoverable) {
                GL11.glFinish();
                if (readback != null) {
                    readback.destroy();
                }
                if (image != null) {
                    image.destroy();
                }
            }
        }
    }

    private void expect(String direction, int expected, int actual) {
        if (expected != actual) {
            throw new IllegalStateException(String.format("sharing self-test failed (%s): expected 0x%08X, got 0x%08X",
                    direction, expected, actual));
        }
        log.info("self-test " + direction + ": ok");
    }

    private static void copyPixel(VkCommandBuffer cmd, long image, long buffer, int index, int x, int y) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.get(0).bufferOffset(index * 4L);
            region.get(0).imageSubresource().set(VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
            region.get(0).imageOffset().set(x, y, 0);
            region.get(0).imageExtent().set(1, 1, 1);
            VK10.vkCmdCopyImageToBuffer(cmd, image, VK10.VK_IMAGE_LAYOUT_GENERAL, buffer, region);
        }
    }

    private static int pixelAt(ExtVkBuffer buffer, int index) {
        long p = buffer.mapped() + index * 4L;
        return (MemoryUtil.memGetByte(p) & 255) << 24 | (MemoryUtil.memGetByte(p + 1) & 255) << 16
                | (MemoryUtil.memGetByte(p + 2) & 255) << 8 | MemoryUtil.memGetByte(p + 3) & 255;
    }

    /**
     * Compares a few pixels of the game's texture with what Vulkan sees in its twin. Stalls once. A difference is
     * reported but not fatal: an animation may have advanced between the two reads.
     */
    private void compare(ExtVkTextures.Check c) {
        int points = 16;
        ExtVkBuffer readback = null;
        int framebuffer = 0;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            framebuffer = ExtVkGl.framebufferFor(c.glSource());
            readback = new ExtVkBuffer(device, points * 4L, VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT, ExtVkBuffer.HOST, "texture check");
            int[] expected = new int[points];
            int[] x = new int[points];
            int[] y = new int[points];
            for (int i = 0; i < points; i++) {
                x[i] = (int) ((i * 0.6180339887 % 1.0) * c.image().width);
                y[i] = (int) ((i + 0.5) / points * c.image().height);
                expected[i] = ExtVkGl.readPixel(framebuffer, x[i], y[i]);
            }
            GL11.glFinish();
            long buffer = readback.handle();
            submitAndWait(stack, cmd -> {
                fullBarrier(stack, cmd);
                for (int i = 0; i < points; i++) {
                    copyPixel(cmd, c.image().handle(), buffer, i, x[i], y[i]);
                }
            }, "texture check", 0L, 0L);
            int same = 0;
            boolean anyContent = false;
            StringBuilder detail = new StringBuilder();
            for (int i = 0; i < points; i++) {
                int actual = pixelAt(readback, i);
                anyContent |= actual != 0;
                if (actual == expected[i]) {
                    same++;
                } else if (detail.length() < 400) {
                    detail.append(String.format(" (%d,%d: game %08X, Vulkan %08X)", x[i], y[i], expected[i], actual));
                }
            }
            String result = same + " of " + points + " sampled pixels match, " + (anyContent ? "has content" : "every sample is EMPTY") + detail;
            if (same >= points / 2) {
                log.milestone("texture check passed: " + result);
            } else {
                monitor.error(ExtVkMonitor.Module.TEXTURES, "texture check failed: " + result, null);
            }
        } catch (Throwable t) {
            if (unrecoverable) {
                throw t;
            }
            monitor.error(ExtVkMonitor.Module.TEXTURES, "texture check could not run", t);
        } finally {
            if (framebuffer != 0) {
                GL30.glDeleteFramebuffers(framebuffer);
            }
            if (readback != null && !unrecoverable) {
                readback.destroy();
            }
            ExtVkGl.drainErrors(log, "after the texture check");
        }
    }

    // ---- GPU progress ----

    private static long markerOffset(int slot, int marker) {
        return ((long) slot * MARKERS + marker) * Integer.BYTES;
    }

    /**
     * Notes that a pass starts. Returns a number for {@link #markEnd}. The GPU itself writes the marks, so they
     * show how far it got before it hung or was lost. 1 = started, 2 = finished.
     */
    public int markBegin(VkCommandBuffer cmd, String label) {
        if (markerBuffer == null || current == null || current.markers >= MARKERS) {
            return -1;
        }
        int marker = current.markers++;
        current.markerNames[marker] = label;
        AMDBufferMarker.vkCmdWriteBufferMarkerAMD(cmd, VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                markerBuffer.handle(), markerOffset(currentIndex, marker), 1);
        return marker;
    }

    public void markEnd(VkCommandBuffer cmd, int marker) {
        if (marker >= 0 && current != null) {
            AMDBufferMarker.vkCmdWriteBufferMarkerAMD(cmd, VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                    markerBuffer.handle(), markerOffset(currentIndex, marker), 2);
        }
    }

    /** May run on the watchdog thread while the render thread is stuck, so it only reads. */
    private String progress() {
        ExtVkBuffer buffer = markerBuffer;
        if (buffer == null || buffer.mapped() == 0L) {
            return "not available on this driver (VK_AMD_buffer_marker missing)";
        }
        StringBuilder out = new StringBuilder();
        for (int s = 0; s < SLOTS; s++) {
            Slot slot = slots[s];
            if (slot == null || !slot.inFlight) {
                continue;
            }
            String finished = "nothing";
            StringBuilder running = new StringBuilder();
            int count = Math.min(slot.markers, MARKERS);
            int done = 0;
            for (int m = 0; m < count; m++) {
                int value = MemoryUtil.memGetInt(buffer.mapped() + markerOffset(s, m));
                if (value == 2) {
                    done++;
                    finished = slot.markerNames[m];
                } else if (value == 1) {
                    running.append(running.length() == 0 ? "" : ", ").append(slot.markerNames[m]);
                }
            }
            out.append(out.length() == 0 ? "" : " | ").append("frame ").append(slot.frame).append(": ").append(done).append('/')
                    .append(count).append(" passes done, last finished: ").append(finished)
                    .append(", started but unfinished: ").append(running.length() == 0 ? "none" : running);
        }
        return out.length() == 0 ? "idle" : out.toString();
    }

    // ---- Shutdown ----

    /** True when the GPU may still use our objects and nothing may be freed any more. */
    public boolean unrecoverable() {
        return unrecoverable;
    }

    public void markUnrecoverable() {
        unrecoverable = true;
    }

    /** The renderer must have released its own objects. Returns false if the GPU was still busy. */
    boolean shutdown() {
        if (unrecoverable) {
            log.info("GPU state is unknown; leaving the resources to the driver. GPU progress: " + progress());
            return false;
        }
        abandonFrame("shutting down");
        GL11.glFinish();
        for (Slot slot : slots) {
            if (!reclaim(slot, 2_000_000_000L)) {
                log.info("frame " + slot.frame + " is still on the GPU; leaving the resources to the driver");
                return false;
            }
        }
        synchronized (queueLock) {
            check(VK10.vkDeviceWaitIdle(device.vk()), "vkDeviceWaitIdle(shutdown)");
        }
        textures.destroy();
        destroyObjects();
        return true;
    }

    private void destroyObjects() {
        if (unrecoverable) {
            return;
        }
        for (Slot slot : slots) {
            if (slot == null) {
                continue;
            }
            if (slot.target != null) {
                slot.target.destroy();
            }
            if (slot.depth != null) {
                slot.depth.destroy();
                slot.depth = null;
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
            if (slot.pool != 0L) {
                VK10.vkDestroyCommandPool(device.vk(), slot.pool, null);
            }
        }
        if (markerBuffer != null) {
            ExtVkBuffer buffer = markerBuffer;
            markerBuffer = null;
            buffer.destroy();
        }
        if (targetFramebuffer != 0) {
            GL30.glDeleteFramebuffers(targetFramebuffer);
            targetFramebuffer = 0;
        }
        if (oneShotPool != 0L) {
            VK10.vkDestroyCommandPool(device.vk(), oneShotPool, null);
            oneShotPool = 0L;
        }
    }
}
