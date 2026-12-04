package dev.comfyfluffy.caustica.extvk;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferDeviceAddressInfo;
import org.lwjgl.vulkan.VkMemoryAllocateFlagsInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;

import java.nio.LongBuffer;

import static dev.comfyfluffy.caustica.extvk.ExtVkDevice.check;

/** A buffer with its own allocation. The preview only needs a handful, so no sub-allocator is involved. */
final class ExtVkBuffer {
    static final int DEVICE_LOCAL = VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
    static final int HOST = VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;

    private final ExtVkDevice device;
    private long buffer;
    private long memory;
    private long allocationSize;
    private long address;
    private long mapped;

    ExtVkBuffer(ExtVkDevice device, long size, int usage, int memoryFlags, String label) {
        this.device = device;
        boolean needsAddress = (usage & VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT) != 0;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer out = stack.mallocLong(1);
            VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack).sType$Default()
                    .size(size).usage(usage).sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE);
            check(VK10.vkCreateBuffer(device.vk(), info, null, out), "vkCreateBuffer(" + label + ", " + size + " bytes)");
            buffer = out.get(0);

            VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
            VK10.vkGetBufferMemoryRequirements(device.vk(), buffer, requirements);
            VkMemoryAllocateInfo allocate = VkMemoryAllocateInfo.calloc(stack).sType$Default()
                    .allocationSize(requirements.size())
                    .memoryTypeIndex(device.memoryType(requirements.memoryTypeBits(), memoryFlags));
            if (needsAddress) {
                allocate.pNext(VkMemoryAllocateFlagsInfo.calloc(stack).sType$Default()
                        .flags(VK12.VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT).address());
            }
            check(VK10.vkAllocateMemory(device.vk(), allocate, null, out),
                    "vkAllocateMemory(" + label + ", " + requirements.size() + " bytes)");
            memory = out.get(0);
            allocationSize = requirements.size();
            device.trackMemory(allocationSize);
            check(VK10.vkBindBufferMemory(device.vk(), buffer, memory, 0), "vkBindBufferMemory(" + label + ")");
            if (needsAddress) {
                address = VK12.vkGetBufferDeviceAddress(device.vk(),
                        VkBufferDeviceAddressInfo.calloc(stack).sType$Default().buffer(buffer));
            }
            if ((memoryFlags & VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) != 0) {
                PointerBuffer pointer = stack.mallocPointer(1);
                check(VK10.vkMapMemory(device.vk(), memory, 0, VK10.VK_WHOLE_SIZE, 0, pointer), "vkMapMemory(" + label + ")");
                mapped = pointer.get(0);
            }
        } catch (Throwable t) {
            destroy();
            throw t;
        }
    }

    long handle() {
        return buffer;
    }

    long address() {
        return address;
    }

    /** Address of the persistent mapping; only valid for host-visible buffers. */
    long mapped() {
        return mapped;
    }

    void destroy() {
        if (buffer != 0L) {
            VK10.vkDestroyBuffer(device.vk(), buffer, null);
            buffer = 0L;
        }
        if (memory != 0L) {
            VK10.vkFreeMemory(device.vk(), memory, null); // also unmaps
            memory = 0L;
            device.trackMemory(-allocationSize);
        }
        mapped = 0L;
    }
}
