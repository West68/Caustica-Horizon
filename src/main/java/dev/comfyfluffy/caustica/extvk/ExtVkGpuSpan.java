package dev.comfyfluffy.caustica.extvk;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import java.nio.LongBuffer;
import java.util.Locale;

/**
 * GPU time of one piece of recorded work, one pair of timestamps per present slot. A slot's results are read
 * when it is recorded again (its fence has passed by then), never waited for. Diagnostics only.
 */
final class ExtVkGpuSpan {
    private final ExtVkDevice device;
    private final long pool;
    private final double periodNanos;
    private final boolean[] written;
    private double sumMs;
    private double maxMs;
    private int count;
    private long windowStart = System.nanoTime();
    private volatile String text = "no samples yet";

    ExtVkGpuSpan(ExtVkDevice device, int slots) {
        this.device = device;
        this.written = new boolean[slots];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties props = VkPhysicalDeviceProperties.malloc(stack);
            VK10.vkGetPhysicalDeviceProperties(device.physical(), props);
            periodNanos = props.limits().timestampPeriod();
            LongBuffer out = stack.mallocLong(1);
            ExtVkDevice.check(VK10.vkCreateQueryPool(device.vk(), VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                    .queryType(VK10.VK_QUERY_TYPE_TIMESTAMP).queryCount(slots * 2), null, out), "vkCreateQueryPool(gpu span)");
            pool = out.get(0);
        }
    }

    /** Before the work, in the slot's command buffer (after its fence was waited). */
    void begin(VkCommandBuffer cmd, int slot) {
        collect(slot);
        VK10.vkCmdResetQueryPool(cmd, pool, slot * 2, 2);
        VK10.vkCmdWriteTimestamp(cmd, VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, pool, slot * 2);
    }

    void end(VkCommandBuffer cmd, int slot) {
        VK10.vkCmdWriteTimestamp(cmd, VK10.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, pool, slot * 2 + 1);
        written[slot] = true;
    }

    private void collect(int slot) {
        if (!written[slot]) {
            return;
        }
        written[slot] = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer times = stack.mallocLong(2);
            int rc = VK10.vkGetQueryPoolResults(device.vk(), pool, slot * 2, 2, times, 8L, VK10.VK_QUERY_RESULT_64_BIT);
            if (rc != VK10.VK_SUCCESS) {
                return;
            }
            double ms = (times.get(1) - times.get(0)) * periodNanos / 1e6;
            if (ms < 0 || ms > 1000) {
                return;
            }
            sumMs += ms;
            maxMs = Math.max(maxMs, ms);
            count++;
        }
        long now = System.nanoTime();
        if (now - windowStart > 1_000_000_000L && count > 0) {
            text = String.format(Locale.ROOT, "%.2f ms average, %.2f max (%d frames)", sumMs / count, maxMs, count);
            sumMs = 0;
            maxMs = 0;
            count = 0;
            windowStart = now;
        }
    }

    String text() {
        return text;
    }

    void destroy() {
        VK10.vkDestroyQueryPool(device.vk(), pool, null);
    }
}
