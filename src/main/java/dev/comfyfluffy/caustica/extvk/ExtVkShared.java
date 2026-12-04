package dev.comfyfluffy.caustica.extvk;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinNT;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.EXTMemoryObject;
import org.lwjgl.opengl.EXTMemoryObjectWin32;
import org.lwjgl.opengl.EXTSemaphore;
import org.lwjgl.opengl.EXTSemaphoreWin32;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRExternalMemoryWin32;
import org.lwjgl.vulkan.KHRExternalSemaphoreWin32;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkExportMemoryAllocateInfo;
import org.lwjgl.vulkan.VkExportSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkExternalImageFormatProperties;
import org.lwjgl.vulkan.VkExternalMemoryImageCreateInfo;
import org.lwjgl.vulkan.VkExternalSemaphoreProperties;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageFormatProperties2;
import org.lwjgl.vulkan.VkImageMemoryRequirementsInfo2;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryDedicatedAllocateInfo;
import org.lwjgl.vulkan.VkMemoryDedicatedRequirements;
import org.lwjgl.vulkan.VkMemoryGetWin32HandleInfoKHR;
import org.lwjgl.vulkan.VkMemoryRequirements2;
import org.lwjgl.vulkan.VkPhysicalDeviceExternalImageFormatInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceExternalSemaphoreInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceImageFormatInfo2;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreGetWin32HandleInfoKHR;

import java.nio.LongBuffer;
import java.util.List;

import static dev.comfyfluffy.caustica.extvk.ExtVkDevice.check;

/** Objects that live in Vulkan and are imported into OpenGL through Windows handles. */
final class ExtVkShared {
    private ExtVkShared() {
    }

    /** OpenGL keeps its own reference after importing, so our handle must always be closed. */
    private static void close(long handle) {
        if (handle != 0L) {
            Kernel32.INSTANCE.CloseHandle(new WinNT.HANDLE(Pointer.createConstant(handle)));
        }
    }

    /** A colour image that Vulkan writes and OpenGL reads. Vulkan layout is always GENERAL outside of commands. */
    static final class Image {
        /** Everything OpenGL may do with the texture has to be declared, not only what Vulkan does with it. */
        private static final int USAGE = VK10.VK_IMAGE_USAGE_STORAGE_BIT | VK10.VK_IMAGE_USAGE_SAMPLED_BIT
                | VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                | VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;

        final int width;
        final int height;
        final int mips;
        private final int format;
        private final int glFormat;
        private final ExtVkDevice device;
        private long image;
        private long memory;
        private long allocationSize;
        private long view;
        private int glMemory;
        private int glTexture;
        private int glFramebuffer;

        /** {@code log} may be null to stay quiet. */
        Image(ExtVkDevice device, int width, int height, int mips, ExtVkLog log) {
            this(device, width, height, mips, VK10.VK_FORMAT_R8G8B8A8_UNORM, GL11.GL_RGBA8, log);
        }

        /** {@code format} and {@code glFormat} must describe the same texels. */
        Image(ExtVkDevice device, int width, int height, int mips, int format, int glFormat, ExtVkLog log) {
            this.format = format;
            this.glFormat = glFormat;
            this.device = device;
            this.width = width;
            this.height = height;
            this.mips = mips;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                requireExportable(stack);
                createVulkan(stack, log);
                createView(stack);
            } catch (Throwable t) {
                destroy();
                throw t;
            }
        }

        private void requireExportable(MemoryStack stack) {
            VkPhysicalDeviceExternalImageFormatInfo external = VkPhysicalDeviceExternalImageFormatInfo.calloc(stack)
                    .sType$Default().handleType(VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT);
            VkPhysicalDeviceImageFormatInfo2 info = VkPhysicalDeviceImageFormatInfo2.calloc(stack).sType$Default()
                    .pNext(external.address()).format(format).type(VK10.VK_IMAGE_TYPE_2D)
                    .tiling(VK10.VK_IMAGE_TILING_OPTIMAL).usage(USAGE);
            VkExternalImageFormatProperties externalProps = VkExternalImageFormatProperties.calloc(stack).sType$Default();
            VkImageFormatProperties2 props = VkImageFormatProperties2.calloc(stack).sType$Default().pNext(externalProps.address());
            check(VK11.vkGetPhysicalDeviceImageFormatProperties2(device.physical(), info, props), "shared image format query");
            int features = externalProps.externalMemoryProperties().externalMemoryFeatures();
            if ((features & VK11.VK_EXTERNAL_MEMORY_FEATURE_EXPORTABLE_BIT) == 0) {
                throw new IllegalStateException("this image format cannot be shared (features " + features + ")");
            }
        }

        private void createVulkan(MemoryStack stack, ExtVkLog log) {
            LongBuffer out = stack.mallocLong(1);
            VkExternalMemoryImageCreateInfo external = VkExternalMemoryImageCreateInfo.calloc(stack).sType$Default()
                    .handleTypes(VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT);
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack).sType$Default().pNext(external.address())
                    .imageType(VK10.VK_IMAGE_TYPE_2D).format(format).mipLevels(mips).arrayLayers(1)
                    .samples(VK10.VK_SAMPLE_COUNT_1_BIT).tiling(VK10.VK_IMAGE_TILING_OPTIMAL).usage(USAGE)
                    .sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED);
            info.extent().set(width, height, 1);
            check(VK10.vkCreateImage(device.vk(), info, null, out), "vkCreateImage(shared " + width + "x" + height + ")");
            image = out.get(0);

            VkMemoryDedicatedRequirements dedicatedReq = VkMemoryDedicatedRequirements.calloc(stack).sType$Default();
            VkMemoryRequirements2 req = VkMemoryRequirements2.calloc(stack).sType$Default().pNext(dedicatedReq.address());
            VK11.vkGetImageMemoryRequirements2(device.vk(),
                    VkImageMemoryRequirementsInfo2.calloc(stack).sType$Default().image(image), req);
            // Always dedicated: some drivers require it for sharing, none forbids it.
            VkMemoryDedicatedAllocateInfo dedicated = VkMemoryDedicatedAllocateInfo.calloc(stack).sType$Default().image(image);
            VkExportMemoryAllocateInfo export = VkExportMemoryAllocateInfo.calloc(stack).sType$Default()
                    .handleTypes(VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT).pNext(dedicated.address());
            allocationSize = req.memoryRequirements().size();
            VkMemoryAllocateInfo allocate = VkMemoryAllocateInfo.calloc(stack).sType$Default().pNext(export.address())
                    .allocationSize(allocationSize)
                    .memoryTypeIndex(device.memoryType(req.memoryRequirements().memoryTypeBits(), ExtVkBuffer.DEVICE_LOCAL));
            check(VK10.vkAllocateMemory(device.vk(), allocate, null, out), "vkAllocateMemory(shared image, " + allocationSize + " bytes)");
            memory = out.get(0);
            device.trackMemory(allocationSize);
            check(VK10.vkBindImageMemory(device.vk(), image, memory, 0), "vkBindImageMemory(shared)");

            PointerBuffer handle = stack.mallocPointer(1);
            check(KHRExternalMemoryWin32.vkGetMemoryWin32HandleKHR(device.vk(),
                    VkMemoryGetWin32HandleInfoKHR.calloc(stack).sType$Default().memory(memory)
                            .handleType(VK11.VK_EXTERNAL_MEMORY_HANDLE_TYPE_OPAQUE_WIN32_BIT), handle),
                    "vkGetMemoryWin32HandleKHR");
            try {
                importIntoOpenGl(handle.get(0));
            } finally {
                close(handle.get(0));
            }
            if (log != null) {
                log.info("shared image " + width + "x" + height + ": " + allocationSize + " bytes, driver wants dedicated memory="
                        + dedicatedReq.requiresDedicatedAllocation() + "/" + dedicatedReq.prefersDedicatedAllocation());
            }
        }

        private void importIntoOpenGl(long handle) {
            glMemory = EXTMemoryObject.glCreateMemoryObjectsEXT();
            EXTMemoryObject.glMemoryObjectParameteriEXT(glMemory, EXTMemoryObject.GL_DEDICATED_MEMORY_OBJECT_EXT, GL11.GL_TRUE);
            EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT(glMemory, allocationSize,
                    EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, handle);
            ExtVkGl.requireNoError("importing the shared memory");

            int oldTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            glTexture = GL11.glGenTextures();
            try {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, glTexture);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, EXTMemoryObject.GL_TEXTURE_TILING_EXT, EXTMemoryObject.GL_OPTIMAL_TILING_EXT);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, mips - 1);
                EXTMemoryObject.glTexStorageMem2DEXT(GL11.GL_TEXTURE_2D, mips, glFormat, width, height, glMemory, 0L);
            } finally {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, oldTexture);
            }
            ExtVkGl.requireNoError("creating the shared texture");
            glFramebuffer = ExtVkGl.framebufferFor(glTexture);
            ExtVkGl.requireNoError("creating the shared framebuffer");
        }

        private void createView(MemoryStack stack) {
            VkImageViewCreateInfo info = VkImageViewCreateInfo.calloc(stack).sType$Default()
                    .image(image).viewType(VK10.VK_IMAGE_VIEW_TYPE_2D).format(format);
            info.subresourceRange().set(VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, mips, 0, 1);
            LongBuffer out = stack.mallocLong(1);
            check(VK10.vkCreateImageView(device.vk(), info, null, out), "vkCreateImageView(shared)");
            view = out.get(0);
        }

        long handle() {
            return image;
        }

        long view() {
            return view;
        }

        long bytes() {
            return allocationSize;
        }

        int glTexture() {
            return glTexture;
        }

        int glFramebuffer() {
            return glFramebuffer;
        }

        /** OpenGL lets go first, then Vulkan frees the memory. Both must be idle. */
        void destroy() {
            if (glFramebuffer != 0) {
                GL30.glDeleteFramebuffers(glFramebuffer);
                glFramebuffer = 0;
            }
            if (glTexture != 0) {
                GL11.glDeleteTextures(glTexture);
                glTexture = 0;
            }
            if (glMemory != 0) {
                EXTMemoryObject.glDeleteMemoryObjectsEXT(glMemory);
                glMemory = 0;
            }
            if (view != 0L) {
                VK10.vkDestroyImageView(device.vk(), view, null);
                view = 0L;
            }
            if (image != 0L) {
                VK10.vkDestroyImage(device.vk(), image, null);
                image = 0L;
            }
            if (memory != 0L) {
                VK10.vkFreeMemory(device.vk(), memory, null);
                memory = 0L;
                device.trackMemory(-allocationSize);
            }
        }
    }

    /** A binary semaphore usable from both sides. Every wait needs exactly one earlier signal. */
    static final class Semaphore {
        private final ExtVkDevice device;
        private long semaphore;
        private int glSemaphore;

        Semaphore(ExtVkDevice device) {
            this.device = device;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkExternalSemaphoreProperties props = VkExternalSemaphoreProperties.calloc(stack).sType$Default();
                VK11.vkGetPhysicalDeviceExternalSemaphoreProperties(device.physical(),
                        VkPhysicalDeviceExternalSemaphoreInfo.calloc(stack).sType$Default()
                                .handleType(VK11.VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT), props);
                if ((props.externalSemaphoreFeatures() & VK11.VK_EXTERNAL_SEMAPHORE_FEATURE_EXPORTABLE_BIT) == 0) {
                    throw new IllegalStateException("semaphores cannot be shared");
                }
                VkExportSemaphoreCreateInfo export = VkExportSemaphoreCreateInfo.calloc(stack).sType$Default()
                        .handleTypes(VK11.VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT);
                LongBuffer out = stack.mallocLong(1);
                check(VK10.vkCreateSemaphore(device.vk(),
                        VkSemaphoreCreateInfo.calloc(stack).sType$Default().pNext(export.address()), null, out),
                        "vkCreateSemaphore(shared)");
                semaphore = out.get(0);

                PointerBuffer handle = stack.mallocPointer(1);
                check(KHRExternalSemaphoreWin32.vkGetSemaphoreWin32HandleKHR(device.vk(),
                        VkSemaphoreGetWin32HandleInfoKHR.calloc(stack).sType$Default().semaphore(semaphore)
                                .handleType(VK11.VK_EXTERNAL_SEMAPHORE_HANDLE_TYPE_OPAQUE_WIN32_BIT), handle),
                        "vkGetSemaphoreWin32HandleKHR");
                try {
                    glSemaphore = EXTSemaphore.glGenSemaphoresEXT();
                    EXTSemaphoreWin32.glImportSemaphoreWin32HandleEXT(glSemaphore,
                            EXTSemaphoreWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, handle.get(0));
                    ExtVkGl.requireNoError("importing the shared semaphore");
                } finally {
                    close(handle.get(0));
                }
            } catch (Throwable t) {
                destroy();
                throw t;
            }
        }

        long handle() {
            return semaphore;
        }

        /** Queues a GPU-side wait for Vulkan; does not block the CPU. */
        void glWait(int... textures) {
            int[] layouts = new int[textures.length];
            java.util.Arrays.fill(layouts, EXTSemaphore.GL_LAYOUT_GENERAL_EXT);
            EXTSemaphore.glWaitSemaphoreEXT(glSemaphore, new int[0], textures, layouts);
        }

        /** Hands the texture back to Vulkan. The flush matters: Vulkan must be able to see the signal. */
        void glSignal(int texture) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                EXTSemaphore.glSignalSemaphoreEXT(glSemaphore, stack.mallocInt(0), stack.ints(texture),
                        stack.ints(EXTSemaphore.GL_LAYOUT_GENERAL_EXT));
            }
            GL11.glFlush();
        }

        /** Hands several textures (or none) over to Vulkan. */
        void glSignal(List<Integer> textures) {
            int[] names = new int[textures.size()];
            int[] layouts = new int[names.length];
            for (int i = 0; i < names.length; i++) {
                names[i] = textures.get(i);
                layouts[i] = EXTSemaphore.GL_LAYOUT_GENERAL_EXT;
            }
            EXTSemaphore.glSignalSemaphoreEXT(glSemaphore, new int[0], names, layouts);
            GL11.glFlush();
        }

        void destroy() {
            if (glSemaphore != 0) {
                EXTSemaphore.glDeleteSemaphoresEXT(glSemaphore);
                glSemaphore = 0;
            }
            if (semaphore != 0L) {
                VK10.vkDestroySemaphore(device.vk(), semaphore, null);
                semaphore = 0L;
            }
        }
    }
}
