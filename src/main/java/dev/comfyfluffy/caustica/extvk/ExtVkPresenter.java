package dev.comfyfluffy.caustica.extvk;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinDef;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.KHRWin32Surface;
import org.lwjgl.vulkan.NVLowLatency2;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandBufferSubmitInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkLatencySleepInfoNV;
import org.lwjgl.vulkan.VkLatencySleepModeInfoNV;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPresentIdKHR;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreSubmitInfo;
import org.lwjgl.vulkan.VkSemaphoreTypeCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreWaitInfo;
import org.lwjgl.vulkan.VkSetLatencyMarkerInfoNV;
import org.lwjgl.vulkan.VkSubmitInfo2;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.lwjgl.vulkan.VkSwapchainLatencyCreateInfoNV;
import org.lwjgl.vulkan.VkWin32SurfaceCreateInfoKHR;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

import static dev.comfyfluffy.caustica.extvk.ExtVkDevice.check;

/**
 * Shows the game's whole picture through a Vulkan swapchain on the external device, instead of OpenGL's own
 * buffer swap. This is what makes DLSS frame generation and Reflex possible while the game draws with OpenGL.
 *
 * <p>Per rendered frame, on the render thread: OpenGL copies the finished picture (and, earlier, the picture
 * without the interface) into one of three shared images, then a submit on the main queue waits for OpenGL and
 * records the generated frames. A present thread then shows the generated frames and the rendered one, evenly
 * spaced, on a queue of its own. Images are stored bottom row first, like OpenGL's and the ray tracer's; only
 * the last copy into the swapchain turns them upright.
 *
 * <p>A failed frame generation only switches frame generation off. Presenting itself cannot fall back to
 * OpenGL once the window belongs to Vulkan; failures are reported and the next frame tries again.
 */
public final class ExtVkPresenter {
    /** Makes extra frames between two rendered ones. Implemented next to the ray tracer. */
    public interface Generator {
        /**
         * Records up to {@code in.count} generated frames into {@code cmd}. Returns how many were recorded: 0 when
         * this frame has no traced picture (menus), which is normal. Throws for real failures.
         */
        int record(VkCommandBuffer cmd, Inputs in);

        /** Generated frames per rendered frame the driver allows (1 = 2x), 0 if unknown yet. */
        int driverLimit();

        String status();

        /** The GPU is idle. */
        void release();
    }

    /** What one generation needs. Images are in the GENERAL layout. */
    public static final class Inputs {
        public long colorView;
        public long colorImage;
        public long hudlessView;
        public long hudlessImage;
        public int format;
        public int width;
        public int height;
        public int count;
        /** The generated frames must not use the history: frame generation was just switched on or changed. */
        public boolean reset;
        public final long[] outputViews = new long[MAX_GENERATED];
        public final long[] outputImages = new long[MAX_GENERATED];
        /** Runs commands now and waits for them, for one-off work such as creating the feature. */
        public Consumer<Consumer<VkCommandBuffer>> runNow;
    }

    public static final int MAX_GENERATED = 3;
    private static final int SLOTS = 3;
    private static final int FORMAT = VK10.VK_FORMAT_R8G8B8A8_UNORM;
    private static final long WAIT_NANOS = 2_000_000_000L;
    private static final long ACQUIRE_NANOS = 1_000_000_000L;

    private static final class Slot {
        final int index;
        ExtVkShared.Image color;
        ExtVkShared.Image hudless;
        final long[] outputs = new long[MAX_GENERATED];
        final long[] outputViews = new long[MAX_GENERATED];
        final long[] outputMemory = new long[MAX_GENERATED];
        boolean outputsFresh;
        ExtVkShared.Semaphore openGlDone;
        long pool;
        VkCommandBuffer base;
        VkCommandBuffer generate;
        long fence;
        boolean fenceInFlight;
        /** presentTimeline value after which the present queue no longer reads this slot. */
        volatile long readUntil;
        /** genTimeline value of the submit that produced this slot's frames. */
        long producedAt;
        int generated;
        long frameId;
        long arrivedNanos;
        boolean hudlessFresh;
        volatile boolean free = true;

        Slot(int index) {
            this.index = index;
        }
    }

    private static final class PresentSync {
        long acquire;
        long fence;
        boolean inFlight;
        VkCommandBuffer cmd;
    }

    private final ExtVkDevice device;
    private final ExtVkCore core;
    private final ExtVkSettings settings;
    /** Frame generation switched in the game's settings (0: as in the settings file), effective at the next frame. */
    private static volatile int liveFrameGeneration;
    /** What the last recorded frame asked for (1 = none), to reset the history when it changes. */
    private int lastWanted = 1;
    /** GPU time of the generated frames (diagnostics; null if the timer could not be made). */
    private ExtVkGpuSpan generationTime;
    private final ExtVkLog log;
    private final ExtVkMonitor monitor;
    private final long window;
    private final VkQueue presentQueue;
    private final Object presentLock;
    private final Slot[] slots = new Slot[SLOTS];
    private final ArrayBlockingQueue<Slot> ready = new ArrayBlockingQueue<>(SLOTS);
    private final Object swapLock = new Object();
    private final Inputs inputs = new Inputs();
    private final AtomicLong presentValue = new AtomicLong();
    private long surface;
    private long genTimeline;
    private long presentTimeline;
    private long reflexTimeline;
    private long genValue;
    private long reflexValue;
    /** Present ID of the game frame being rendered, 0 while Reflex is off. Tags every game-frame queue submit. */
    static volatile long submitPresentId;
    private boolean outOfBandSent;
    private long oneShotPool;
    private long presentPool;
    private PresentSync[] syncs = new PresentSync[0];
    private int syncCursor;

    // Swapchain, owned by the present thread (read under swapLock by Reflex calls).
    private long swapchain;
    private long[] swapImages = new long[0];
    private long[] renderDone = new long[0];
    private int swapFormat;
    private int swapWidth;
    private int swapHeight;
    private int swapMode = -1;
    private boolean recreate = true;
    private volatile boolean vsync = true;

    /** HDR10 output (present=vulkan, hdr=on, frame generation off); null otherwise. */
    private ExtVkHdr hdr;
    private int swapColorSpace = KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
    private Generator generator;
    private boolean generatorFailed;
    private String generatorNote = "off";
    private final Thread thread;
    private volatile boolean running = true;
    private volatile boolean broken;
    private Slot current;
    private int cursor;
    private long frameId;
    private int width;
    private int height;

    // Statistics, written by the present thread.
    private volatile long realShown;
    private volatile long generatedShown;
    private volatile long skipped;
    private volatile long lateDropped;
    private long statLate;
    private volatile double intervalMs;
    private long lastArrival;
    private long statWindow;
    private long statReal;
    private long statGenerated;
    private volatile String rate = "-";

    ExtVkPresenter(ExtVkDevice device, ExtVkCore core, ExtVkSettings settings, ExtVkLog log, ExtVkMonitor monitor, long window) {
        this.device = device;
        this.core = core;
        this.settings = settings;
        this.log = log;
        this.monitor = monitor;
        this.window = window;
        this.presentQueue = device.presentQueue();
        this.presentLock = device.presentQueue() == device.queue() ? core.queueLock() : new Object();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            createSurface(stack);
            genTimeline = timeline(stack);
            presentTimeline = timeline(stack);
            reflexTimeline = timeline(stack);
            oneShotPool = pool(stack, VK10.VK_COMMAND_POOL_CREATE_TRANSIENT_BIT, device.queueFamily());
            presentPool = pool(stack, VK10.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT, device.queueFamily());
            for (int i = 0; i < SLOTS; i++) {
                Slot slot = new Slot(i);
                slots[i] = slot;
                slot.pool = pool(stack, VK10.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT, device.queueFamily());
                PointerBuffer out = stack.mallocPointer(2);
                check(VK10.vkAllocateCommandBuffers(device.vk(), VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                        .commandPool(slot.pool).level(VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(2), out),
                        "vkAllocateCommandBuffers(present slot)");
                slot.base = new VkCommandBuffer(out.get(0), device.vk());
                slot.generate = new VkCommandBuffer(out.get(1), device.vk());
                LongBuffer fence = stack.mallocLong(1);
                check(VK10.vkCreateFence(device.vk(), VkFenceCreateInfo.calloc(stack).sType$Default(), null, fence), "vkCreateFence(present slot)");
                slot.fence = fence.get(0);
                slot.openGlDone = new ExtVkShared.Semaphore(device);
            }
        } catch (Throwable t) {
            destroyObjects();
            throw t;
        }
        if (settings.hdr) {
            if (settings.frameGeneration > 1) {
                log.warn("HDR output needs frame generation off; showing SDR");
            } else if (!device.swapchainColorSpace()) {
                log.warn("HDR output: the Vulkan driver lists no HDR colour spaces (VK_EXT_swapchain_colorspace); showing SDR");
            } else {
                try {
                    hdr = new ExtVkHdr(device, SLOTS);
                } catch (Throwable t) {
                    hdr = null;
                    monitor.error(ExtVkMonitor.Module.DISPLAY, "HDR output could not be set up; showing SDR", t);
                }
            }
        }
        inputs.format = FORMAT;
        inputs.runNow = this::runNow;
        thread = new Thread(this::presentLoop, "Caustica Vulkan present");
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY - 1);
        thread.start();
        monitor.gauge("presenting", this::describe);
        monitor.gauge("present rate", () -> rate);
        monitor.gauge("frame generation", () -> generatorNote);
        try {
            generationTime = new ExtVkGpuSpan(device, SLOTS);
            monitor.gauge("frame generation gpu", generationTime::text);
        } catch (Throwable t) {
            generationTime = null;
            log.warn("timing the generated frames is not possible: " + t);
        }
        log.milestone("Vulkan presenting ready: own present queue=" + (presentQueue != device.queue()) + ", Reflex="
                + device.lowLatency() + ", frame generation=" + settings.frameGeneration + "x");
    }

    // ---- Set-up ----

    private void createSurface(MemoryStack stack) {
        long hwnd = GLFWNativeWin32.glfwGetWin32Window(window);
        if (hwnd == 0L) {
            throw new IllegalStateException("the game window has no Windows handle");
        }
        WinDef.HMODULE module = Kernel32.INSTANCE.GetModuleHandle(null);
        long instance = module == null ? 0L : Pointer.nativeValue(module.getPointer());
        LongBuffer out = stack.mallocLong(1);
        check(KHRWin32Surface.vkCreateWin32SurfaceKHR(device.instance(), VkWin32SurfaceCreateInfoKHR.calloc(stack).sType$Default()
                .hinstance(instance).hwnd(hwnd), null, out), "vkCreateWin32SurfaceKHR");
        surface = out.get(0);
        IntBuffer supported = stack.mallocInt(1);
        check(KHRSurface.vkGetPhysicalDeviceSurfaceSupportKHR(device.physical(), device.queueFamily(), surface, supported),
                "vkGetPhysicalDeviceSurfaceSupportKHR");
        if (supported.get(0) == 0) {
            throw new IllegalStateException("the graphics queue cannot present to the game window");
        }
    }

    private long timeline(MemoryStack stack) {
        VkSemaphoreTypeCreateInfo type = VkSemaphoreTypeCreateInfo.calloc(stack).sType$Default()
                .semaphoreType(VK12.VK_SEMAPHORE_TYPE_TIMELINE).initialValue(0);
        LongBuffer out = stack.mallocLong(1);
        check(VK10.vkCreateSemaphore(device.vk(), VkSemaphoreCreateInfo.calloc(stack).sType$Default().pNext(type.address()), null, out),
                "vkCreateSemaphore(timeline)");
        return out.get(0);
    }

    private long binary(MemoryStack stack) {
        LongBuffer out = stack.mallocLong(1);
        check(VK10.vkCreateSemaphore(device.vk(), VkSemaphoreCreateInfo.calloc(stack).sType$Default(), null, out), "vkCreateSemaphore");
        return out.get(0);
    }

    private long pool(MemoryStack stack, int flags, int family) {
        LongBuffer out = stack.mallocLong(1);
        check(VK10.vkCreateCommandPool(device.vk(), VkCommandPoolCreateInfo.calloc(stack).sType$Default().flags(flags)
                .queueFamilyIndex(family), null, out), "vkCreateCommandPool(present)");
        return out.get(0);
    }

    /** From the settings menu: 1 = off, 2..4 = multiplier. No restart. */
    public static void setFrameGeneration(int multiplier) {
        liveFrameGeneration = Math.max(1, Math.min(MAX_GENERATED + 1, multiplier));
    }

    /** The multiplier in use: the menu's choice, or the file's. HDR set up at start-up keeps it off. */
    private int frameGeneration() {
        if (hdr != null) {
            return 1;
        }
        int live = liveFrameGeneration;
        return live > 0 ? live : settings.frameGeneration;
    }

    public void setGenerator(Generator generator) {
        this.generator = generator;
        generatorNote = frameGeneration() <= 1 ? "off in the settings" : "waiting for the first traced frame";
    }

    /** From the game's vsync option. */
    public void setVsync(boolean on) {
        if (vsync != on) {
            vsync = on;
            recreate = true;
        }
    }

    public boolean broken() {
        return broken;
    }

    // ---- Render thread ----

    /** Picks this frame's slot, waiting until the present queue no longer reads it. */
    private Slot begin(int w, int h) {
        if (current != null) {
            if (current.color.width != w || current.color.height != h) {
                resize(current, w, h); // the window changed size between the two copies
                current.hudlessFresh = false;
            }
            return current;
        }
        Slot slot = slots[cursor];
        cursor = (cursor + 1) % SLOTS;
        long deadline = System.nanoTime() + WAIT_NANOS;
        while (!slot.free) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("the present thread did not release a frame in 2 s (" + describe() + ")");
            }
            LockSupport.parkNanos(100_000L);
        }
        waitTimeline(presentTimeline, slot.readUntil, "present queue still reads the frame");
        if (slot.fenceInFlight) {
            check(VK10.vkWaitForFences(device.vk(), slot.fence, true, WAIT_NANOS), "vkWaitForFences(present slot)");
            slot.fenceInFlight = false;
        }
        if (slot.color == null || slot.color.width != w || slot.color.height != h) {
            resize(slot, w, h);
        }
        slot.hudlessFresh = false;
        if (hdr != null) {
            hdr.newFrame(slot.index);
        }
        current = slot;
        return slot;
    }

    private void waitTimeline(long semaphore, long value, String what) {
        if (value <= 0) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSemaphoreWaitInfo info = VkSemaphoreWaitInfo.calloc(stack).sType$Default().semaphoreCount(1)
                    .pSemaphores(stack.longs(semaphore)).pValues(stack.longs(value));
            int result = VK12.vkWaitSemaphores(device.vk(), info, WAIT_NANOS);
            if (result == VK10.VK_TIMEOUT) {
                throw new IllegalStateException(what + " after 2 s");
            }
            check(result, "vkWaitSemaphores(" + what + ")");
        }
    }

    private void resize(Slot slot, int w, int h) {
        GL11.glFinish();
        if (slot.color != null) {
            slot.color.destroy();
            slot.color = null;
        }
        if (slot.hudless != null) {
            slot.hudless.destroy();
            slot.hudless = null;
        }
        destroyOutputs(slot);
        slot.color = new ExtVkShared.Image(device, w, h, 1, null);
        slot.hudless = new ExtVkShared.Image(device, w, h, 1, null);
        createOutputs(slot, w, h);
        if (hdr != null) {
            hdr.resize(slot.index, w, h, slot.color, this::runNow);
        }
        ExtVkShared.Image color = slot.color;
        ExtVkShared.Image hudless = slot.hudless;
        // Before OpenGL writes anything: moving to GENERAL later would discard it.
        runNow(cmd -> {
            toGeneral(cmd, color.handle());
            toGeneral(cmd, hudless.handle());
            for (long image : slot.outputs) {
                toGeneral(cmd, image);
            }
        });
        log.info("present frame " + slot.index + " is now " + w + "x" + h);
    }

    private void createOutputs(Slot slot, int w, int h) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int i = 0; i < MAX_GENERATED; i++) {
                LongBuffer out = stack.mallocLong(1);
                VkImageCreateInfo info = VkImageCreateInfo.calloc(stack).sType$Default().imageType(VK10.VK_IMAGE_TYPE_2D)
                        .format(FORMAT).mipLevels(1).arrayLayers(1).samples(VK10.VK_SAMPLE_COUNT_1_BIT)
                        .tiling(VK10.VK_IMAGE_TILING_OPTIMAL).sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE)
                        .initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED)
                        .usage(VK10.VK_IMAGE_USAGE_STORAGE_BIT | VK10.VK_IMAGE_USAGE_SAMPLED_BIT
                                | VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT
                                | VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT);
                info.extent().set(w, h, 1);
                check(VK10.vkCreateImage(device.vk(), info, null, out), "vkCreateImage(generated frame)");
                slot.outputs[i] = out.get(0);
                VkMemoryRequirements req = VkMemoryRequirements.calloc(stack);
                VK10.vkGetImageMemoryRequirements(device.vk(), slot.outputs[i], req);
                check(VK10.vkAllocateMemory(device.vk(), VkMemoryAllocateInfo.calloc(stack).sType$Default()
                        .allocationSize(req.size()).memoryTypeIndex(device.memoryType(req.memoryTypeBits(), ExtVkBuffer.DEVICE_LOCAL)),
                        null, out), "vkAllocateMemory(generated frame)");
                slot.outputMemory[i] = out.get(0);
                device.trackMemory(req.size());
                check(VK10.vkBindImageMemory(device.vk(), slot.outputs[i], slot.outputMemory[i], 0), "vkBindImageMemory(generated frame)");
                VkImageViewCreateInfo view = VkImageViewCreateInfo.calloc(stack).sType$Default().image(slot.outputs[i])
                        .viewType(VK10.VK_IMAGE_VIEW_TYPE_2D).format(FORMAT);
                view.subresourceRange().set(VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                check(VK10.vkCreateImageView(device.vk(), view, null, out), "vkCreateImageView(generated frame)");
                slot.outputViews[i] = out.get(0);
            }
        }
    }

    private void destroyOutputs(Slot slot) {
        for (int i = 0; i < MAX_GENERATED; i++) {
            if (slot.outputViews[i] != 0L) {
                VK10.vkDestroyImageView(device.vk(), slot.outputViews[i], null);
                slot.outputViews[i] = 0L;
            }
            if (slot.outputs[i] != 0L) {
                VK10.vkDestroyImage(device.vk(), slot.outputs[i], null);
                slot.outputs[i] = 0L;
            }
            if (slot.outputMemory[i] != 0L) {
                VK10.vkFreeMemory(device.vk(), slot.outputMemory[i], null);
                slot.outputMemory[i] = 0L;
            }
        }
    }

    /**
     * The picture without the interface, for frame generation. Called before the interface is drawn into
     * {@code framebuffer}; skipped frames simply generate without it.
     */
    public void captureHudless(int framebuffer, int w, int h) {
        if (broken || frameGeneration() <= 1 || generatorFailed || generator == null) {
            return;
        }
        try {
            Slot slot = begin(w, h);
            ExtVkGl.copy(framebuffer, w, h, slot.hudless.glFramebuffer(), w, h);
            slot.hudlessFresh = true;
        } catch (Throwable t) {
            monitor.error(ExtVkMonitor.Module.FRAMEGEN, "copying the picture without the interface failed", t);
        }
    }

    /** HDR: the ray tracer's PQ image of this frame, recorded into its own command buffer (render thread). */
    public void copyHdr(VkCommandBuffer cmd, long source, int w, int h) {
        if (broken || hdr == null || !hdr.active) {
            return;
        }
        try {
            Slot slot = begin(w, h);
            hdr.copyWorld(cmd, slot.index, source, w, h);
        } catch (Throwable t) {
            monitor.error(ExtVkMonitor.Module.DISPLAY, "copying the HDR picture failed; this frame is shown in SDR", t);
        }
    }

    /** HDR: the picture right after the ray traced world was put into {@code framebuffer}, before anything else. */
    public void captureWorld(int framebuffer, int w, int h) {
        if (broken || hdr == null || !hdr.active) {
            return;
        }
        try {
            Slot slot = begin(w, h);
            ExtVkGl.copy(framebuffer, w, h, hdr.world[slot.index].glFramebuffer(), w, h);
            hdr.worldFresh[slot.index] = true;
        } catch (Throwable t) {
            monitor.error(ExtVkMonitor.Module.DISPLAY, "copying the world picture for HDR failed", t);
        }
    }

    /**
     * Shows the finished picture in {@code framebuffer} (the game's main target). Returns false if nothing could
     * be shown; the caller has nothing else to fall back to, so this only matters for the log.
     */
    public boolean present(int framebuffer, int w, int h) {
        if (broken) {
            return false;
        }
        if (w <= 0 || h <= 0) {
            return false;
        }
        Slot slot;
        try {
            monitor.step(ExtVkMonitor.Module.PRESENT, "waiting for a free present frame");
            slot = begin(w, h);
            monitor.step(ExtVkMonitor.Module.PRESENT, "copying the picture");
            ExtVkGl.copy(framebuffer, w, h, slot.color.glFramebuffer(), w, h);
        } catch (Throwable t) {
            current = null;
            monitor.error(ExtVkMonitor.Module.PRESENT, "preparing the frame failed", t);
            return false;
        }
        current = null;
        // From here on OpenGL has signalled; a failure before the submit leaves the semaphore signalled for good.
        try {
            monitor.step(ExtVkMonitor.Module.PRESENT, "OpenGL hands the picture to Vulkan");
            slot.openGlDone.glSignal(hdr != null && hdr.world[slot.index] != null
                    ? List.of(slot.color.glTexture(), slot.hudless.glTexture(), hdr.world[slot.index].glTexture())
                    : List.of(slot.color.glTexture(), slot.hudless.glTexture()));
            int generated = recordGeneration(slot);
            monitor.step(ExtVkMonitor.Module.PRESENT, "submitting");
            submitFrame(slot, generated);
        } catch (Throwable t) {
            broken = true;
            monitor.error(ExtVkMonitor.Module.PRESENT, "submitting the frame failed; presenting stops", t);
            log.failure("Vulkan presenting stopped", t);
            return false;
        }
        slot.generated = slot.generated < 0 ? 0 : slot.generated;
        slot.frameId = ++frameId;
        slot.arrivedNanos = System.nanoTime();
        slot.free = false;
        marker(NVLowLatency2.VK_LATENCY_MARKER_RENDERSUBMIT_END_NV, slot.frameId);
        if (!ready.offer(slot)) {
            slot.free = true; // cannot happen: there are as many places as slots
        }
        monitor.ok(ExtVkMonitor.Module.PRESENT);
        return true;
    }

    /** Records the generated frames into the slot's second command buffer. Never throws. */
    private int recordGeneration(Slot slot) {
        slot.generated = 0;
        int multiplier = frameGeneration();
        if (multiplier <= 1 || generator == null || generatorFailed) {
            if (multiplier <= 1 && lastWanted > 1) {
                generatorNote = hdr != null ? "off: HDR output is on (switch HDR off and restart for frame generation)"
                        : "off in the settings";
            }
            lastWanted = 1;
            return 0;
        }
        int wanted = Math.min(MAX_GENERATED, multiplier - 1);
        inputs.reset = wanted != lastWanted;
        lastWanted = wanted;
        int limit = generator.driverLimit();
        int count = limit > 0 ? Math.min(wanted, limit) : wanted;
        inputs.colorView = slot.color.view();
        inputs.colorImage = slot.color.handle();
        inputs.hudlessView = slot.hudlessFresh ? slot.hudless.view() : 0L;
        inputs.hudlessImage = slot.hudlessFresh ? slot.hudless.handle() : 0L;
        inputs.width = slot.color.width;
        inputs.height = slot.color.height;
        inputs.count = count;
        for (int i = 0; i < MAX_GENERATED; i++) {
            inputs.outputViews[i] = slot.outputViews[i];
            inputs.outputImages[i] = slot.outputs[i];
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            monitor.step(ExtVkMonitor.Module.FRAMEGEN, "recording generated frames");
            check(VK10.vkResetCommandBuffer(slot.generate, 0), "vkResetCommandBuffer(generate)");
            check(VK10.vkBeginCommandBuffer(slot.generate, VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "vkBeginCommandBuffer(generate)");
            fullBarrier(stack, slot.generate);
            if (generationTime != null) {
                generationTime.begin(slot.generate, slot.index);
            }
            int made = generator.record(slot.generate, inputs);
            fullBarrier(stack, slot.generate);
            if (generationTime != null) {
                generationTime.end(slot.generate, slot.index);
            }
            check(VK10.vkEndCommandBuffer(slot.generate), "vkEndCommandBuffer(generate)");
            slot.generated = Math.max(0, Math.min(made, count));
            generatorNote = generator.status() + "; requested " + multiplier + "x"
                    + (limit > 0 && limit < wanted ? ", the driver allows " + (limit + 1) + "x" : "")
                    + ", interface hint " + (slot.hudlessFresh ? "yes" : "no");
            if (made > 0) {
                monitor.ok(ExtVkMonitor.Module.FRAMEGEN);
            }
            return slot.generated;
        } catch (Throwable t) {
            generatorFailed = true;
            slot.generated = 0;
            generatorNote = "stopped after an error (see caustica-extvk.log): " + t;
            monitor.error(ExtVkMonitor.Module.FRAMEGEN, "frame generation failed; it stays off, the game keeps running", t);
            try {
                VK10.vkResetCommandBuffer(slot.generate, 0);
            } catch (Throwable ignored) {
                // the buffer is not submitted either way
            }
            return 0;
        }
    }

    private void submitFrame(Slot slot, int generated) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            check(VK10.vkResetCommandBuffer(slot.base, 0), "vkResetCommandBuffer(present base)");
            check(VK10.vkBeginCommandBuffer(slot.base, VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "vkBeginCommandBuffer(present base)");
            fullBarrier(stack, slot.base); // what OpenGL wrote, for every later use
            if (hdr != null && hdr.active) {
                hdr.compose(slot.base, slot.index, dev.comfyfluffy.caustica.CausticaConfig.Rt.Hdr.paperWhiteNits());
            }
            check(VK10.vkEndCommandBuffer(slot.base), "vkEndCommandBuffer(present base)");
            long all = KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR;
            VkSemaphoreSubmitInfo.Buffer waits = VkSemaphoreSubmitInfo.calloc(1, stack);
            waits.get(0).sType$Default().semaphore(slot.openGlDone.handle()).stageMask(all);
            long value = ++genValue;
            VkSemaphoreSubmitInfo.Buffer signals = VkSemaphoreSubmitInfo.calloc(1, stack);
            signals.get(0).sType$Default().semaphore(genTimeline).value(value).stageMask(all);
            VkCommandBufferSubmitInfo.Buffer commands = VkCommandBufferSubmitInfo.calloc(generated > 0 ? 2 : 1, stack);
            commands.get(0).sType$Default().commandBuffer(slot.base);
            if (generated > 0) {
                commands.get(1).sType$Default().commandBuffer(slot.generate);
            }
            check(VK10.vkResetFences(device.vk(), slot.fence), "vkResetFences(present slot)");
            VkSubmitInfo2.Buffer info = VkSubmitInfo2.calloc(1, stack).sType$Default()
                    .pWaitSemaphoreInfos(waits).pCommandBufferInfos(commands).pSignalSemaphoreInfos(signals)
                    .pNext(latencySubmit(stack));
            synchronized (core.queueLock()) {
                check(KHRSynchronization2.vkQueueSubmit2KHR(device.queue(), info, slot.fence), "vkQueueSubmit2KHR(present frame)");
            }
            slot.fenceInFlight = true;
            slot.producedAt = value;
        }
    }

    private void runNow(Consumer<VkCommandBuffer> record) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer out = stack.mallocPointer(1);
            check(VK10.vkAllocateCommandBuffers(device.vk(), VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                    .commandPool(oneShotPool).level(VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1), out),
                    "vkAllocateCommandBuffers(present one-off)");
            VkCommandBuffer cmd = new VkCommandBuffer(out.get(0), device.vk());
            LongBuffer fence = stack.mallocLong(1);
            check(VK10.vkCreateFence(device.vk(), VkFenceCreateInfo.calloc(stack).sType$Default(), null, fence), "vkCreateFence(one-off)");
            try {
                check(VK10.vkBeginCommandBuffer(cmd, VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                        .flags(VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "vkBeginCommandBuffer(one-off)");
                fullBarrier(stack, cmd);
                record.accept(cmd);
                fullBarrier(stack, cmd);
                check(VK10.vkEndCommandBuffer(cmd), "vkEndCommandBuffer(one-off)");
                VkCommandBufferSubmitInfo.Buffer commands = VkCommandBufferSubmitInfo.calloc(1, stack);
                commands.get(0).sType$Default().commandBuffer(cmd);
                synchronized (core.queueLock()) {
                    check(KHRSynchronization2.vkQueueSubmit2KHR(device.queue(),
                            VkSubmitInfo2.calloc(1, stack).sType$Default().pCommandBufferInfos(commands), fence.get(0)),
                            "vkQueueSubmit2KHR(one-off)");
                }
                int result = VK10.vkWaitForFences(device.vk(), fence, true, 8_000_000_000L);
                if (result != VK10.VK_SUCCESS) {
                    broken = true; // the GPU may still use the buffer
                    check(result == VK10.VK_TIMEOUT ? -1 : result, "one-off present work");
                }
            } finally {
                if (!broken) {
                    VK10.vkDestroyFence(device.vk(), fence.get(0), null);
                    VK10.vkFreeCommandBuffers(device.vk(), oneShotPool, cmd);
                }
            }
        }
    }

    static void toGeneralImage(VkCommandBuffer cmd, long image) {
        toGeneral(cmd, image);
    }

    static void memoryBarrierAll(MemoryStack stack, VkCommandBuffer cmd) {
        fullBarrier(stack, cmd);
    }

    private static void toGeneral(VkCommandBuffer cmd, long image) {
        if (image == 0L) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType$Default().dstAccessMask(VK10.VK_ACCESS_MEMORY_READ_BIT | VK10.VK_ACCESS_MEMORY_WRITE_BIT)
                    .oldLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK10.VK_IMAGE_LAYOUT_GENERAL)
                    .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(image).subresourceRange().set(VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            VK10.vkCmdPipelineBarrier(cmd, VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                    0, null, null, barrier);
        }
    }

    private static void fullBarrier(MemoryStack stack, VkCommandBuffer cmd) {
        VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default().srcAccessMask(VK10.VK_ACCESS_MEMORY_WRITE_BIT)
                .dstAccessMask(VK10.VK_ACCESS_MEMORY_READ_BIT | VK10.VK_ACCESS_MEMORY_WRITE_BIT);
        VK10.vkCmdPipelineBarrier(cmd, VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                0, barrier, null, null);
    }

    // ---- Reflex ----

    /** Start of a game loop iteration: waits as long as Reflex says, then marks the start of the simulation. */
    public void frameStart() {
        if (broken || settings.reflex == 0 || !device.lowLatency()) {
            return;
        }
        long value;
        synchronized (swapLock) {
            if (swapchain == 0L) {
                return;
            }
            value = ++reflexValue;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                int result = NVLowLatency2.vkLatencySleepNV(device.vk(), swapchain, VkLatencySleepInfoNV.calloc(stack)
                        .sType$Default().signalSemaphore(reflexTimeline).value(value));
                if (result != VK10.VK_SUCCESS) {
                    monitor.error(ExtVkMonitor.Module.REFLEX, "vkLatencySleepNV returned " + result, null);
                    return;
                }
            }
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int result = VK12.vkWaitSemaphores(device.vk(), VkSemaphoreWaitInfo.calloc(stack).sType$Default().semaphoreCount(1)
                    .pSemaphores(stack.longs(reflexTimeline)).pValues(stack.longs(value)), 100_000_000L);
            if (result == VK10.VK_TIMEOUT) {
                monitor.error(ExtVkMonitor.Module.REFLEX, "the Reflex sleep did not end within 100 ms", null);
            }
        }
        marker(NVLowLatency2.VK_LATENCY_MARKER_SIMULATION_START_NV, frameId + 1);
        monitor.ok(ExtVkMonitor.Module.REFLEX);
    }

    /** Between the game update and drawing. */
    public void renderStart() {
        submitPresentId = !broken && settings.reflex != 0 && device.lowLatency() && swapchain != 0L ? frameId + 1 : 0L;
        marker(NVLowLatency2.VK_LATENCY_MARKER_SIMULATION_END_NV, frameId + 1);
        marker(NVLowLatency2.VK_LATENCY_MARKER_RENDERSUBMIT_START_NV, frameId + 1);
    }

    /** pNext for a game-frame submit: ties the GPU work to its present ID so Reflex can measure and pace it. */
    static long latencySubmit(MemoryStack stack) {
        long id = submitPresentId;
        return id == 0L ? 0L : org.lwjgl.vulkan.VkLatencySubmissionPresentIdNV.calloc(stack).sType$Default()
                .presentID(id).address();
    }

    private void marker(int marker, long id) {
        if (settings.reflex == 0 || !device.lowLatency()) {
            return;
        }
        synchronized (swapLock) {
            if (swapchain == 0L) {
                return;
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                NVLowLatency2.vkSetLatencyMarkerNV(device.vk(), swapchain, VkSetLatencyMarkerInfoNV.calloc(stack)
                        .sType$Default().presentID(id).marker(marker));
            }
        }
    }

    // ---- Present thread ----

    private void presentLoop() {
        while (running) {
            Slot slot;
            try {
                slot = ready.poll(200, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                return;
            }
            if (slot == null) {
                continue;
            }
            try {
                show(slot);
            } catch (Throwable t) {
                monitor.error(ExtVkMonitor.Module.PRESENT, "showing a frame failed; the next frame tries again", t);
                recreate = true;
                try {
                    release(slot); // the generated frames must still be waited for
                } catch (Throwable inner) {
                    broken = true;
                    monitor.error(ExtVkMonitor.Module.PRESENT, "the present queue does not work; presenting stops", inner);
                    return;
                }
            } finally {
                slot.free = true;
            }
        }
    }

    private void show(Slot slot) {
        long now = System.nanoTime();
        if (lastArrival != 0L) {
            double delta = (slot.arrivedNanos - lastArrival) / 1e6;
            intervalMs = delta > 200 || intervalMs == 0 ? delta : intervalMs * 0.9 + delta * 0.1;
        }
        lastArrival = slot.arrivedNanos;
        if (recreate || swapchain == 0L) {
            createSwapchain();
        }
        if (swapchain == 0L) { // minimised
            skipped += 1 + slot.generated;
            release(slot);
            return;
        }
        int total = slot.generated + 1;
        // Frames are spread evenly over one rendered-frame interval. Behind schedule, the old code showed every
        // generated frame at once (step 0): three pictures within a millisecond, then a full interval with none,
        // which reads as a hitch. Now a generated frame that is already late by half a step, or any while the next
        // rendered frame is waiting, is left out and the real one keeps its place: an even cadence with one frame
        // fewer instead of a burst. Counted as "late generated frames dropped".
        // The schedule starts when showing starts (not when the frame arrived: the wait for generation would make
        // the first generated frame look late every time, leaving 2x out of 3x). Behind, the next rendered frame
        // already waiting, the frames are packed into half the time instead of being dropped; only a frame the
        // present itself made late (a stall) is left out.
        boolean behind = !ready.isEmpty();
        double step = total > 1 ? Math.min(intervalMs, 50.0) / total * (behind ? 0.5 : 1.0) : 0.0;
        long start = System.nanoTime();
        for (int i = 0; i < total; i++) {
            boolean real = i == total - 1;
            long target = start + (long) (i * step * 1e6);
            // Late generated frames are shown, not dropped: the schedule moves to now so the rest keep their spacing.
            long late = System.nanoTime() - target;
            if (late > 0L) {
                start += late;
                target += late;
            }
            waitUntil(target);
            long source = !real ? slot.outputs[i] : hdr != null && hdr.active ? hdr.output(slot.index) : slot.color.handle();
            if (!showOne(slot, source, real)) {
                if (real) {
                    release(slot);
                }
                skipped++;
            } else if (real) {
                realShown++;
                statReal++;
            } else {
                generatedShown++;
                statGenerated++;
            }
        }
        if (now - statWindow >= 1_000_000_000L) {
            double seconds = (now - statWindow) / 1e9;
            rate = statWindow == 0 ? "-" : String.format(Locale.ROOT, "%.0f shown/s (%.0f rendered + %.0f generated), frame interval %.1f ms, skipped %d, late generated frames dropped %.0f/s (%d in total)",
                    (statReal + statGenerated) / seconds, statReal / seconds, statGenerated / seconds, intervalMs, skipped, statLate / seconds, lateDropped);
            statWindow = now;
            statLate = 0;
            statReal = 0;
            statGenerated = 0;
        }
    }

    private static void waitUntil(long target) {
        long left = target - System.nanoTime();
        if (left > 2_000_000L) {
            LockSupport.parkNanos(left - 1_500_000L);
        }
        while (System.nanoTime() < target) {
            Thread.onSpinWait();
        }
    }

    /** Signals that the present queue is done with the slot, without showing anything. */
    private void release(Slot slot) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long all = KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR;
            VkSemaphoreSubmitInfo.Buffer waits = VkSemaphoreSubmitInfo.calloc(1, stack);
            waits.get(0).sType$Default().semaphore(genTimeline).value(slot.producedAt).stageMask(all);
            long value = presentValue.incrementAndGet();
            VkSemaphoreSubmitInfo.Buffer signals = VkSemaphoreSubmitInfo.calloc(1, stack);
            signals.get(0).sType$Default().semaphore(presentTimeline).value(value).stageMask(all);
            synchronized (presentLock) {
                check(KHRSynchronization2.vkQueueSubmit2KHR(presentQueue, VkSubmitInfo2.calloc(1, stack).sType$Default()
                        .pWaitSemaphoreInfos(waits).pSignalSemaphoreInfos(signals), 0L), "vkQueueSubmit2KHR(release)");
            }
            slot.readUntil = value;
        }
    }

    /** Copies one image into the swapchain and presents it. False if it was skipped. */
    private boolean showOne(Slot slot, long source, boolean real) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PresentSync sync = syncs[syncCursor];
            syncCursor = (syncCursor + 1) % syncs.length;
            if (sync.inFlight) {
                check(VK10.vkWaitForFences(device.vk(), sync.fence, true, WAIT_NANOS), "vkWaitForFences(present)");
                sync.inFlight = false;
            }
            IntBuffer index = stack.mallocInt(1);
            int acquired = KHRSwapchain.vkAcquireNextImageKHR(device.vk(), swapchain, ACQUIRE_NANOS, sync.acquire, 0L, index);
            if (acquired == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR) {
                recreate = true;
                return false;
            }
            if (acquired == VK10.VK_TIMEOUT || acquired == VK10.VK_NOT_READY) {
                monitor.error(ExtVkMonitor.Module.PRESENT, "no swapchain image within 1 s", null);
                return false;
            }
            if (acquired == KHRSwapchain.VK_SUBOPTIMAL_KHR) {
                recreate = true;
            } else {
                check(acquired, "vkAcquireNextImageKHR");
            }
            int image = index.get(0);
            VkCommandBuffer cmd = sync.cmd;
            check(VK10.vkResetCommandBuffer(cmd, 0), "vkResetCommandBuffer(present)");
            check(VK10.vkBeginCommandBuffer(cmd, VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "vkBeginCommandBuffer(present)");
            layout(stack, cmd, swapImages[image], VK10.VK_IMAGE_LAYOUT_UNDEFINED, VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    0, VK10.VK_ACCESS_TRANSFER_WRITE_BIT);
            VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
            region.get(0).srcSubresource().set(VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
            region.get(0).dstSubresource().set(VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
            region.get(0).srcOffsets(1).set(slot.color.width, slot.color.height, 1);
            // Bottom row first in the source, top row first in the swapchain.
            region.get(0).dstOffsets(0).set(0, swapHeight, 0);
            region.get(0).dstOffsets(1).set(swapWidth, 0, 1);
            boolean sameSize = slot.color.width == swapWidth && slot.color.height == swapHeight;
            VK10.vkCmdBlitImage(cmd, source, VK10.VK_IMAGE_LAYOUT_GENERAL, swapImages[image],
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region, sameSize ? VK10.VK_FILTER_NEAREST : VK10.VK_FILTER_LINEAR);
            layout(stack, cmd, swapImages[image], VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                    VK10.VK_ACCESS_TRANSFER_WRITE_BIT, 0);
            check(VK10.vkEndCommandBuffer(cmd), "vkEndCommandBuffer(present)");

            long all = KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR;
            VkSemaphoreSubmitInfo.Buffer waits = VkSemaphoreSubmitInfo.calloc(2, stack);
            waits.get(0).sType$Default().semaphore(sync.acquire).stageMask(all);
            waits.get(1).sType$Default().semaphore(genTimeline).value(slot.producedAt).stageMask(all);
            long value = presentValue.incrementAndGet();
            VkSemaphoreSubmitInfo.Buffer signals = VkSemaphoreSubmitInfo.calloc(2, stack);
            signals.get(0).sType$Default().semaphore(renderDone[image]).stageMask(all);
            signals.get(1).sType$Default().semaphore(presentTimeline).value(value).stageMask(all);
            VkCommandBufferSubmitInfo.Buffer commands = VkCommandBufferSubmitInfo.calloc(1, stack);
            commands.get(0).sType$Default().commandBuffer(cmd);
            check(VK10.vkResetFences(device.vk(), sync.fence), "vkResetFences(present)");
            VkPresentInfoKHR present = VkPresentInfoKHR.calloc(stack).sType$Default()
                    .pWaitSemaphores(stack.longs(renderDone[image])).swapchainCount(1)
                    .pSwapchains(stack.longs(swapchain)).pImageIndices(stack.ints(image));
            if (real && device.presentId()) {
                present.pNext(VkPresentIdKHR.calloc(stack).sType$Default().swapchainCount(1)
                        .pPresentIds(stack.longs(slot.frameId)).address());
            }
            int presented;
            synchronized (presentLock) {
                check(KHRSynchronization2.vkQueueSubmit2KHR(presentQueue, VkSubmitInfo2.calloc(1, stack).sType$Default()
                        .pWaitSemaphoreInfos(waits).pCommandBufferInfos(commands).pSignalSemaphoreInfos(signals), sync.fence),
                        "vkQueueSubmit2KHR(present copy)");
                sync.inFlight = true;
                slot.readUntil = value;
                if (real) {
                    marker(NVLowLatency2.VK_LATENCY_MARKER_PRESENT_START_NV, slot.frameId);
                }
                presented = KHRSwapchain.vkQueuePresentKHR(presentQueue, present);
                if (real) {
                    marker(NVLowLatency2.VK_LATENCY_MARKER_PRESENT_END_NV, slot.frameId);
                }
            }
            if (presented == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR || presented == KHRSwapchain.VK_SUBOPTIMAL_KHR) {
                recreate = true;
            } else {
                check(presented, "vkQueuePresentKHR");
            }
            return true;
        }
    }

    private static void layout(MemoryStack stack, VkCommandBuffer cmd, long image, int from, int to, int srcAccess, int dstAccess) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default().srcAccessMask(srcAccess | VK10.VK_ACCESS_MEMORY_WRITE_BIT)
                .dstAccessMask(dstAccess | VK10.VK_ACCESS_MEMORY_READ_BIT).oldLayout(from).newLayout(to)
                .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .image(image).subresourceRange().set(VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
        VK10.vkCmdPipelineBarrier(cmd, VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                0, null, null, barrier);
    }

    /** On the present thread. Leaves {@code swapchain} at 0 while the window has no area. */
    private void createSwapchain() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSurfaceCapabilitiesKHR caps = VkSurfaceCapabilitiesKHR.calloc(stack);
            check(KHRSurface.vkGetPhysicalDeviceSurfaceCapabilitiesKHR(device.physical(), surface, caps), "vkGetPhysicalDeviceSurfaceCapabilitiesKHR");
            int w = caps.currentExtent().width();
            int h = caps.currentExtent().height();
            if (w == -1 || h == -1) { // the surface follows the swapchain; use the picture's size
                w = slots[0].color != null ? slots[0].color.width : 1;
                h = slots[0].color != null ? slots[0].color.height : 1;
            }
            if (w == 0 || h == 0) {
                destroySwapchain();
                return;
            }
            waitPresentIdle();
            int format = chooseFormat(stack);
            int mode = chooseMode(stack);
            int count = Math.max(caps.minImageCount() + 1, 3);
            if (caps.maxImageCount() > 0) {
                count = Math.min(count, caps.maxImageCount());
            }
            VkSwapchainCreateInfoKHR info = VkSwapchainCreateInfoKHR.calloc(stack).sType$Default().surface(surface)
                    .minImageCount(count).imageFormat(format).imageColorSpace(swapColorSpace)
                    .imageArrayLayers(1).imageUsage(VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .imageSharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE).preTransform(caps.currentTransform())
                    .compositeAlpha(KHRSurface.VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR).presentMode(mode).clipped(true)
                    .oldSwapchain(swapchain);
            info.imageExtent().set(w, h);
            if (device.lowLatency()) {
                info.pNext(VkSwapchainLatencyCreateInfoNV.calloc(stack).sType$Default().latencyModeEnable(true).address());
            }
            LongBuffer out = stack.mallocLong(1);
            check(KHRSwapchain.vkCreateSwapchainKHR(device.vk(), info, null, out), "vkCreateSwapchainKHR(" + w + "x" + h + ")");
            long created = out.get(0);
            synchronized (swapLock) {
                destroySwapchainObjects();
                swapchain = created;
            }
            IntBuffer n = stack.mallocInt(1);
            check(KHRSwapchain.vkGetSwapchainImagesKHR(device.vk(), swapchain, n, null), "vkGetSwapchainImagesKHR(count)");
            LongBuffer images = stack.mallocLong(n.get(0));
            check(KHRSwapchain.vkGetSwapchainImagesKHR(device.vk(), swapchain, n, images), "vkGetSwapchainImagesKHR");
            swapImages = new long[n.get(0)];
            renderDone = new long[n.get(0)];
            for (int i = 0; i < swapImages.length; i++) {
                swapImages[i] = images.get(i);
                renderDone[i] = binary(stack);
            }
            if (syncs.length < swapImages.length + 1) {
                createSyncs(stack, swapImages.length + 1);
            }
            swapFormat = format;
            swapWidth = w;
            swapHeight = h;
            swapMode = mode;
            recreate = false;
            if (device.lowLatency()) {
                synchronized (swapLock) {
                    int result = NVLowLatency2.vkSetLatencySleepModeNV(device.vk(), swapchain, VkLatencySleepModeInfoNV.calloc(stack)
                            .sType$Default().lowLatencyMode(settings.reflex > 0).lowLatencyBoost(settings.reflex == 2)
                            .minimumIntervalUs(0));
                    if (result != VK10.VK_SUCCESS) {
                        monitor.error(ExtVkMonitor.Module.REFLEX, "vkSetLatencySleepModeNV returned " + result, null);
                    }
                }
                // The present queue shows generated frames too: out of band, so Reflex does not count it as game work.
                if (settings.reflex > 0 && !outOfBandSent && presentQueue.address() != device.queue().address()) {
                    NVLowLatency2.vkQueueNotifyOutOfBandNV(presentQueue, org.lwjgl.vulkan.VkOutOfBandQueueTypeInfoNV.calloc(stack)
                            .sType$Default().queueType(NVLowLatency2.VK_OUT_OF_BAND_QUEUE_TYPE_PRESENT_NV));
                    outOfBandSent = true;
                    log.info("Reflex: present queue marked out of band");
                }
            }
            log.info("swapchain " + w + "x" + h + ", " + swapImages.length + " images, format " + format + ", " + modeName(mode)
                    + (device.lowLatency() ? ", Reflex " + (settings.reflex == 0 ? "off" : settings.reflex == 2 ? "boost" : "on") : ""));
            monitor.ok(ExtVkMonitor.Module.DISPLAY);
        }
    }

    private int chooseFormat(MemoryStack stack) {
        IntBuffer n = stack.mallocInt(1);
        check(KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(device.physical(), surface, n, null), "vkGetPhysicalDeviceSurfaceFormatsKHR(count)");
        VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.calloc(n.get(0), stack);
        check(KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(device.physical(), surface, n, formats), "vkGetPhysicalDeviceSurfaceFormatsKHR");
        if (hdr != null) {
            for (int i = 0; i < formats.capacity(); i++) {
                if (formats.get(i).format() == VK10.VK_FORMAT_A2B10G10R10_UNORM_PACK32
                        && formats.get(i).colorSpace() == ExtVkHdr.COLOR_SPACE_HDR10
                        && canBlitTo(stack, VK10.VK_FORMAT_A2B10G10R10_UNORM_PACK32)) {
                    if (!hdr.active) {
                        log.info("HDR10 output on (paper white " + dev.comfyfluffy.caustica.CausticaConfig.Rt.Hdr.paperWhiteNits() + " nits)");
                    }
                    swapColorSpace = ExtVkHdr.COLOR_SPACE_HDR10;
                    hdr.active = true;
                    ExtVk.hdrPresenting(true);
                    return VK10.VK_FORMAT_A2B10G10R10_UNORM_PACK32;
                }
            }
            if (hdr.active || swapColorSpace != KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                log.warn("the window no longer offers HDR10 (Windows HDR switched off?); showing SDR");
            } else {
                log.warn("HDR output: this display does not offer HDR10 now; switch on HDR in Windows display settings. Showing SDR");
            }
            hdr.active = false;
            ExtVk.hdrPresenting(false);
        }
        swapColorSpace = KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR;
        // The picture is already display-encoded, so the swapchain must not encode again: UNORM, not SRGB.
        int[] wanted = {VK10.VK_FORMAT_B8G8R8A8_UNORM, VK10.VK_FORMAT_R8G8B8A8_UNORM, VK10.VK_FORMAT_A2B10G10R10_UNORM_PACK32};
        for (int format : wanted) {
            for (int i = 0; i < formats.capacity(); i++) {
                if (formats.get(i).format() == format && formats.get(i).colorSpace() == KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR
                        && canBlitTo(stack, format)) {
                    return format;
                }
            }
        }
        throw new IllegalStateException("the window offers no 8-bit UNORM format that can be copied into");
    }

    private boolean canBlitTo(MemoryStack stack, int format) {
        VkFormatProperties props = VkFormatProperties.calloc(stack);
        VK10.vkGetPhysicalDeviceFormatProperties(device.physical(), format, props);
        return (props.optimalTilingFeatures() & VK10.VK_FORMAT_FEATURE_BLIT_DST_BIT) != 0;
    }

    private int chooseMode(MemoryStack stack) {
        IntBuffer n = stack.mallocInt(1);
        check(KHRSurface.vkGetPhysicalDeviceSurfacePresentModesKHR(device.physical(), surface, n, null), "vkGetPhysicalDeviceSurfacePresentModesKHR(count)");
        IntBuffer modes = stack.mallocInt(n.get(0));
        check(KHRSurface.vkGetPhysicalDeviceSurfacePresentModesKHR(device.physical(), surface, n, modes), "vkGetPhysicalDeviceSurfacePresentModesKHR");
        if (vsync) {
            return KHRSurface.VK_PRESENT_MODE_FIFO_KHR;
        }
        boolean immediate = false;
        boolean mailbox = false;
        for (int i = 0; i < n.get(0); i++) {
            immediate |= modes.get(i) == KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR;
            mailbox |= modes.get(i) == KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR;
        }
        return immediate ? KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR : mailbox ? KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR
                : KHRSurface.VK_PRESENT_MODE_FIFO_KHR;
    }

    private static String modeName(int mode) {
        return switch (mode) {
            case KHRSurface.VK_PRESENT_MODE_FIFO_KHR -> "vsync (FIFO)";
            case KHRSurface.VK_PRESENT_MODE_IMMEDIATE_KHR -> "no vsync (IMMEDIATE)";
            case KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR -> "no vsync (MAILBOX)";
            default -> "mode " + mode;
        };
    }

    private void createSyncs(MemoryStack stack, int count) {
        destroySyncs();
        syncs = new PresentSync[count];
        PointerBuffer cmds = stack.mallocPointer(count);
        check(VK10.vkAllocateCommandBuffers(device.vk(), VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                .commandPool(presentPool).level(VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(count), cmds),
                "vkAllocateCommandBuffers(present)");
        for (int i = 0; i < count; i++) {
            PresentSync sync = new PresentSync();
            sync.acquire = binary(stack);
            LongBuffer fence = stack.mallocLong(1);
            check(VK10.vkCreateFence(device.vk(), VkFenceCreateInfo.calloc(stack).sType$Default(), null, fence), "vkCreateFence(present)");
            sync.fence = fence.get(0);
            sync.cmd = new VkCommandBuffer(cmds.get(i), device.vk());
            syncs[i] = sync;
        }
        syncCursor = 0;
    }

    private void waitPresentIdle() {
        synchronized (presentLock) {
            check(VK10.vkQueueWaitIdle(presentQueue), "vkQueueWaitIdle(present)");
        }
        for (PresentSync sync : syncs) {
            sync.inFlight = false;
        }
    }

    private void destroySwapchain() {
        if (swapchain == 0L) {
            return;
        }
        waitPresentIdle();
        synchronized (swapLock) {
            destroySwapchainObjects();
        }
    }

    /** Destroys the old swapchain's semaphores and the swapchain itself; the present queue must be idle. */
    private void destroySwapchainObjects() {
        for (long semaphore : renderDone) {
            VK10.vkDestroySemaphore(device.vk(), semaphore, null);
        }
        renderDone = new long[0];
        swapImages = new long[0];
        if (swapchain != 0L) {
            KHRSwapchain.vkDestroySwapchainKHR(device.vk(), swapchain, null);
            swapchain = 0L;
        }
    }

    private void destroySyncs() {
        for (PresentSync sync : syncs) {
            VK10.vkDestroySemaphore(device.vk(), sync.acquire, null);
            VK10.vkDestroyFence(device.vk(), sync.fence, null);
            VK10.vkFreeCommandBuffers(device.vk(), presentPool, sync.cmd);
        }
        syncs = new PresentSync[0];
    }

    private String describe() {
        return (broken ? "STOPPED after an error; " : "") + (swapchain == 0L ? "no swapchain (minimised?)"
                : swapWidth + "x" + swapHeight + " " + modeName(swapMode) + ", " + swapImages.length + " images")
                + ", shown " + realShown + " rendered + " + generatedShown + " generated, skipped " + skipped
                + ", Reflex " + (!device.lowLatency() ? "unsupported" : settings.reflex == 0 ? "off" : settings.reflex == 2 ? "boost" : "on");
    }

    // ---- Shutdown ----

    /** On the render thread with the OpenGL context current. Returns false if the GPU state is unknown. */
    boolean destroy() {
        running = false;
        thread.interrupt();
        try {
            thread.join(3000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (thread.isAlive() || broken) {
            log.info("the present thread or queue did not stop cleanly; leaving its objects to the driver");
            return false;
        }
        try {
            GL11.glFinish();
            synchronized (core.queueLock()) {
                check(VK10.vkQueueWaitIdle(device.queue()), "vkQueueWaitIdle(present shutdown)");
            }
            synchronized (presentLock) {
                check(VK10.vkQueueWaitIdle(presentQueue), "vkQueueWaitIdle(present shutdown)");
            }
            if (generator != null) {
                generator.release();
            }
            destroyObjects();
            return true;
        } catch (Throwable t) {
            log.info("presenter cleanup failed, the driver frees the rest: " + t);
            return false;
        }
    }

    private void destroyObjects() {
        if (generationTime != null) {
            generationTime.destroy();
            generationTime = null;
        }
        synchronized (swapLock) {
            destroySwapchainObjects();
        }
        destroySyncs();
        if (hdr != null) {
            ExtVk.hdrPresenting(false);
            hdr.destroy();
            hdr = null;
        }
        for (Slot slot : slots) {
            if (slot == null) {
                continue;
            }
            if (slot.color != null) {
                slot.color.destroy();
            }
            if (slot.hudless != null) {
                slot.hudless.destroy();
            }
            destroyOutputs(slot);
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
        for (long pool : new long[]{oneShotPool, presentPool}) {
            if (pool != 0L) {
                VK10.vkDestroyCommandPool(device.vk(), pool, null);
            }
        }
        oneShotPool = 0L;
        presentPool = 0L;
        for (long semaphore : new long[]{genTimeline, presentTimeline, reflexTimeline}) {
            if (semaphore != 0L) {
                VK10.vkDestroySemaphore(device.vk(), semaphore, null);
            }
        }
        genTimeline = presentTimeline = reflexTimeline = 0L;
        if (surface != 0L) {
            KHRSurface.vkDestroySurfaceKHR(device.instance(), surface, null);
            surface = 0L;
        }
    }
}
