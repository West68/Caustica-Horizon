package dev.comfyfluffy.caustica.rt;

import dev.comfyfluffy.caustica.CausticaConfig;
import dev.comfyfluffy.caustica.CausticaMod;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceOpacityMicromapPropertiesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;

/** The external device is created with everything the renderer needs; this only remembers what it can do. */
public final class RtDeviceBringup {
    public static final boolean REQUESTED_AT_STARTUP = CausticaConfig.Rt.ENABLED.value();
    private static boolean requested;
    private static boolean ext;
    private static boolean micromaps;
    private static boolean noNvReorder;
    private static int computeFamily = -1;
    private static int maxOpacityLevel;

    private RtDeviceBringup() {
    }

    public static void configureExternal(VkDevice device, String reorder, boolean opacityMicromaps, boolean wideLines,
                                         float lineWidth, int overlaySamples, int computeQueueFamily, int vendorId,
                                         int driverVersion, String deviceName) {
        if (!REQUESTED_AT_STARTUP) {
            return;
        }
        ext = "EXT".equals(reorder);
        micromaps = opacityMicromaps && CausticaConfig.Rt.Omm.ENABLED.value();
        maxOpacityLevel = micromaps ? queryMaxOpacityLevel(device) : 0;
        computeFamily = computeQueueFamily;
        noNvReorder = InvocationReorderPolicy.disable(vendorId, deviceName, driverVersion,
                System.getProperty("caustica.rt.disableReorder"));
        requested = true;
        CausticaMod.LOGGER.info("Ray tracing on the external device: SER={}, opacityMicromap={}, raygen={}",
                reorder, micromaps, worldRaygenShader());
    }

    private static int queryMaxOpacityLevel(VkDevice device) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceOpacityMicromapPropertiesEXT omm = VkPhysicalDeviceOpacityMicromapPropertiesEXT.calloc(stack).sType$Default();
            VkPhysicalDeviceProperties2 properties = VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(omm.address());
            VK12.vkGetPhysicalDeviceProperties2(device.getPhysicalDevice(), properties);
            return omm.maxOpacity4StateSubdivisionLevel();
        }
    }

    public static boolean rtRequested() {
        return requested;
    }

    public static String worldRaygenShader() {
        if (ext) {
            return "world.rgen.spv";
        }
        return noNvReorder ? "world_nv_noreorder.rgen.spv" : "world_nv.rgen.spv";
    }

    public static boolean ommEnabled() {
        return micromaps;
    }

    public static int maxOpacity4StateSubdivisionLevel() {
        return maxOpacityLevel;
    }

    public static boolean reflexEnabled() {
        return false;
    }

    public static boolean computeQueueReserved() {
        return requested;
    }

    public static int computeQueueFamilyIndex() {
        return computeFamily;
    }

    public static int computeQueueIndex() {
        return 0;
    }
}
