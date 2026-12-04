package dev.comfyfluffy.caustica.extvk;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.KHRWin32Surface;
import org.lwjgl.vulkan.VK;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackDataEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCreateInfoEXT;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkLayerProperties;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructureFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructurePropertiesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceIDProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.lwjgl.vulkan.VkPhysicalDeviceRayQueryFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceRayTracingPipelineFeaturesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkQueueFamilyProperties;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT;
import static org.lwjgl.vulkan.EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME;
import static org.lwjgl.vulkan.EXTDebugUtils.vkCreateDebugUtilsMessengerEXT;
import static org.lwjgl.vulkan.EXTDebugUtils.vkDestroyDebugUtilsMessengerEXT;

/** Caustica's own Vulkan device with ray tracing, on the same GPU and driver as the game's OpenGL context. */
final class ExtVkDevice {
    private static final String VALIDATION_LAYER = "VK_LAYER_KHRONOS_validation";
    private static final String RT_PIPELINE = "VK_KHR_ray_tracing_pipeline";
    private static final List<String> REQUIRED = List.of(
            "VK_KHR_acceleration_structure",
            "VK_KHR_deferred_host_operations",
            "VK_KHR_ray_query",
            "VK_KHR_external_memory_win32",
            "VK_KHR_external_semaphore_win32");
    /** Not used by the preview; reported because the full renderer will need or want them. */
    private static final List<String> REPORTED = List.of(
            "VK_KHR_ray_tracing_position_fetch",
            "VK_NV_ray_tracing_invocation_reorder",
            "VK_EXT_ray_tracing_invocation_reorder",
            "VK_EXT_opacity_micromap",
            "VK_EXT_memory_budget",
            "VK_NVX_binary_import",
            "VK_NVX_image_view_handle",
            "VK_KHR_push_descriptor");

    private final ExtVkLog log;
    private VkInstance instance;
    private VkDebugUtilsMessengerCallbackEXT debugCallback;
    private long debugMessenger;
    private int validationMessages;
    private VkPhysicalDevice physical;
    private VkDevice device;
    private VkQueue queue;
    private int queueFamily = -1;
    private VkQueue computeQueue;
    private int computeFamily = -1;
    private int computeIndex;
    private ExtVkCore.Features features;
    private boolean bufferMarkers;
    private boolean abandoned;
    private int scratchAlignment;
    private float timestampPeriod;
    private boolean timestamps;
    private int[] memoryTypeFlags;
    private long allocatedBytes;
    /** Instance has VK_KHR_surface and VK_KHR_win32_surface. */
    private boolean surfaceInstance;
    /** Instance has VK_EXT_swapchain_colorspace (HDR swapchains). */
    private boolean swapchainColorSpace;
    /** Device can present to windows (swapchain enabled, graphics queue supports it). */
    private boolean presentable;
    private boolean lowLatency;
    private boolean presentId;
    private VkQueue presentQueue;

    private ExtVkDevice(ExtVkLog log) {
        this.log = log;
    }

    boolean swapchainColorSpace() {
        return swapchainColorSpace;
    }

    /** {@code full} enables everything the complete renderer needs instead of just ray queries. */
    static ExtVkDevice create(ExtVkGl.Identity gl, boolean validation, boolean full, ExtVkSettings settings, ExtVkLog log) {
        ExtVkDevice d = new ExtVkDevice(log);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            log.stage("vulkan-instance");
            d.createInstance(stack, validation, full && settings.vulkanPresent);
            log.stage("vulkan-gpu-match");
            d.selectPhysicalDevice(stack, gl);
            log.stage("vulkan-device");
            if (full) {
                d.createFullDevice(stack, settings);
            } else {
                d.createDevice(stack);
            }
            return d;
        } catch (Throwable t) {
            d.destroy();
            throw t;
        }
    }

    private void createInstance(MemoryStack stack, boolean validation, boolean present) {
        int version = VK.getInstanceVersionSupported();
        log.info("Vulkan loader supports " + version(version));
        if (version < VK12.VK_API_VERSION_1_2) {
            throw new IllegalStateException("Vulkan 1.2 is required, the loader only supports " + version(version));
        }
        boolean layer = validation && hasValidationLayer(stack);
        boolean debug = layer && instanceExtensions(stack).contains(VK_EXT_DEBUG_UTILS_EXTENSION_NAME);
        if (validation && !debug) {
            log.warn("validation was requested, but the layer or VK_EXT_debug_utils is not installed");
        }
        VkApplicationInfo app = VkApplicationInfo.calloc(stack).sType$Default()
                .pApplicationName(stack.UTF8("Caustica external Vulkan"))
                .apiVersion(VK12.VK_API_VERSION_1_2);
        VkInstanceCreateInfo info = VkInstanceCreateInfo.calloc(stack).sType$Default().pApplicationInfo(app);
        if (layer) {
            info.ppEnabledLayerNames(stack.pointers(stack.UTF8(VALIDATION_LAYER)));
        }
        List<String> wanted = new ArrayList<>();
        if (debug) {
            wanted.add(VK_EXT_DEBUG_UTILS_EXTENSION_NAME);
        }
        if (present) {
            Set<String> available = instanceExtensions(stack);
            surfaceInstance = available.contains("VK_KHR_surface") && available.contains("VK_KHR_win32_surface");
            log.info("presenting with Vulkan: VK_KHR_surface/VK_KHR_win32_surface available=" + surfaceInstance);
            if (surfaceInstance) {
                wanted.add("VK_KHR_surface");
                wanted.add("VK_KHR_win32_surface");
                if (available.contains("VK_EXT_swapchain_colorspace")) {
                    wanted.add("VK_EXT_swapchain_colorspace"); // lists the HDR10 colour space (ExtVkHdr)
                    swapchainColorSpace = true;
                }
            }
        }
        if (!wanted.isEmpty()) {
            PointerBuffer names = stack.mallocPointer(wanted.size());
            for (String name : wanted) {
                names.put(stack.UTF8(name));
            }
            info.ppEnabledExtensionNames(names.flip());
        }
        PointerBuffer out = stack.mallocPointer(1);
        check(VK10.vkCreateInstance(info, null, out), "vkCreateInstance");
        instance = new VkInstance(out.get(0), info);
        if (debug) {
            createMessenger(stack);
        }
    }

    private void createMessenger(MemoryStack stack) {
        debugCallback = VkDebugUtilsMessengerCallbackEXT.create((severity, types, data, user) -> {
            if (validationMessages++ < 200) {
                log.info("VALIDATION " + VkDebugUtilsMessengerCallbackDataEXT.create(data).pMessageString());
            }
            return VK10.VK_FALSE;
        });
        VkDebugUtilsMessengerCreateInfoEXT info = VkDebugUtilsMessengerCreateInfoEXT.calloc(stack).sType$Default()
                .messageSeverity(VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT)
                .messageType(VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT | VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT)
                .pfnUserCallback(debugCallback);
        LongBuffer out = stack.mallocLong(1);
        check(vkCreateDebugUtilsMessengerEXT(instance, info, null, out), "vkCreateDebugUtilsMessengerEXT");
        debugMessenger = out.get(0);
        log.info("validation layer active");
    }

    /** Memory and semaphores can only be shared inside one driver on one GPU, so there is no fallback here. */
    private void selectPhysicalDevice(MemoryStack stack, ExtVkGl.Identity gl) {
        IntBuffer count = stack.mallocInt(1);
        check(VK10.vkEnumeratePhysicalDevices(instance, count, null), "vkEnumeratePhysicalDevices(count)");
        if (count.get(0) == 0) {
            throw new IllegalStateException("no Vulkan GPU found");
        }
        PointerBuffer handles = stack.mallocPointer(count.get(0));
        check(VK10.vkEnumeratePhysicalDevices(instance, count, handles), "vkEnumeratePhysicalDevices");
        for (int i = 0; i < count.get(0); i++) {
            VkPhysicalDevice candidate = new VkPhysicalDevice(handles.get(i), instance);
            VkPhysicalDeviceIDProperties id = VkPhysicalDeviceIDProperties.calloc(stack).sType$Default();
            VkPhysicalDeviceProperties2 props = VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(id.address());
            VK11.vkGetPhysicalDeviceProperties2(candidate, props);
            boolean sameGpu = gl.matchesDevice(bytes(id.deviceUUID()));
            boolean sameDriver = gl.matchesDriver(bytes(id.driverUUID()));
            int api = props.properties().apiVersion();
            log.info("GPU " + i + ": " + props.properties().deviceNameString() + ", Vulkan " + version(api)
                    + ", same GPU as OpenGL=" + sameGpu + ", same driver=" + sameDriver);
            if (physical == null && sameGpu && sameDriver && api >= VK12.VK_API_VERSION_1_2) {
                physical = candidate;
            }
        }
        if (physical == null) {
            throw new IllegalStateException("no Vulkan 1.2 GPU matches the game's OpenGL GPU and driver "
                    + "(on laptops, make the game use the NVIDIA GPU)");
        }
    }

    private void createDevice(MemoryStack stack) {
        Set<String> available = deviceExtensions(stack);
        List<String> missing = new ArrayList<>();
        for (String name : REQUIRED) {
            if (!available.contains(name)) {
                missing.add(name);
            }
        }
        for (String name : REPORTED) {
            log.info("for the full renderer: " + name + "=" + available.contains(name));
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("missing Vulkan extensions: " + missing);
        }

        boolean rtPipeline = available.contains(RT_PIPELINE);
        VkPhysicalDeviceVulkan12Features has12 = VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default();
        VkPhysicalDeviceAccelerationStructureFeaturesKHR hasAs =
                VkPhysicalDeviceAccelerationStructureFeaturesKHR.calloc(stack).sType$Default().pNext(has12.address());
        VkPhysicalDeviceRayQueryFeaturesKHR hasQuery =
                VkPhysicalDeviceRayQueryFeaturesKHR.calloc(stack).sType$Default().pNext(hasAs.address());
        VkPhysicalDeviceRayTracingPipelineFeaturesKHR hasPipeline =
                VkPhysicalDeviceRayTracingPipelineFeaturesKHR.calloc(stack).sType$Default().pNext(hasQuery.address());
        VkPhysicalDeviceFeatures2 has = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default()
                .pNext(rtPipeline ? hasPipeline.address() : hasQuery.address());
        VK11.vkGetPhysicalDeviceFeatures2(physical, has);
        rtPipeline &= hasPipeline.rayTracingPipeline();
        log.info("features: bufferDeviceAddress=" + has12.bufferDeviceAddress() + " accelerationStructure="
                + hasAs.accelerationStructure() + " rayQuery=" + hasQuery.rayQuery() + " rayTracingPipeline=" + rtPipeline);
        if (!has12.bufferDeviceAddress() || !hasAs.accelerationStructure() || !hasQuery.rayQuery()) {
            throw new IllegalStateException("the GPU does not support hardware ray queries");
        }

        selectQueueFamily(stack);

        List<String> names = new ArrayList<>(REQUIRED);
        if (rtPipeline) {
            names.add(RT_PIPELINE);
        }
        PointerBuffer extensions = stack.mallocPointer(names.size());
        for (String name : names) {
            extensions.put(stack.UTF8(name));
        }
        extensions.flip();

        VkPhysicalDeviceVulkan12Features use12 =
                VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default().bufferDeviceAddress(true);
        VkPhysicalDeviceAccelerationStructureFeaturesKHR useAs = VkPhysicalDeviceAccelerationStructureFeaturesKHR
                .calloc(stack).sType$Default().accelerationStructure(true).pNext(use12.address());
        VkPhysicalDeviceRayQueryFeaturesKHR useQuery = VkPhysicalDeviceRayQueryFeaturesKHR
                .calloc(stack).sType$Default().rayQuery(true).pNext(useAs.address());
        VkPhysicalDeviceRayTracingPipelineFeaturesKHR usePipeline = VkPhysicalDeviceRayTracingPipelineFeaturesKHR
                .calloc(stack).sType$Default().rayTracingPipeline(true).pNext(useQuery.address());

        VkDeviceQueueCreateInfo.Buffer queues = VkDeviceQueueCreateInfo.calloc(1, stack);
        queues.get(0).sType$Default().queueFamilyIndex(queueFamily).pQueuePriorities(stack.floats(1.0f));
        VkDeviceCreateInfo info = VkDeviceCreateInfo.calloc(stack).sType$Default()
                .pNext(rtPipeline ? usePipeline.address() : useQuery.address())
                .pQueueCreateInfos(queues)
                .ppEnabledExtensionNames(extensions);
        PointerBuffer out = stack.mallocPointer(1);
        check(VK10.vkCreateDevice(physical, info, null, out), "vkCreateDevice");
        device = new VkDevice(out.get(0), physical, info);
        VK10.vkGetDeviceQueue(device, queueFamily, 0, out);
        queue = new VkQueue(out.get(0), device);
        readProperties(stack);
        log.milestone("ray query device ready, queue family " + queueFamily + ", scratch alignment " + scratchAlignment
                + ", RT pipeline=" + rtPipeline);
    }

    private void readProperties(MemoryStack stack) {
        VkPhysicalDeviceAccelerationStructurePropertiesKHR asProps =
                VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(stack).sType$Default();
        VkPhysicalDeviceProperties2 props = VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(asProps.address());
        VK11.vkGetPhysicalDeviceProperties2(physical, props);
        scratchAlignment = Math.max(1, asProps.minAccelerationStructureScratchOffsetAlignment());
        timestampPeriod = props.properties().limits().timestampPeriod();

        VkPhysicalDeviceMemoryProperties memory = VkPhysicalDeviceMemoryProperties.calloc(stack);
        VK10.vkGetPhysicalDeviceMemoryProperties(physical, memory);
        memoryTypeFlags = new int[memory.memoryTypeCount()];
        for (int i = 0; i < memoryTypeFlags.length; i++) {
            memoryTypeFlags[i] = memory.memoryTypes(i).propertyFlags();
        }
    }

    // ---- The complete renderer ----

    /** Every extension and feature the shaders and passes rely on; see docs/EXTERNAL_VULKAN.md. */
    private static final List<String> FULL_REQUIRED = List.of(
            "VK_KHR_acceleration_structure",
            "VK_KHR_deferred_host_operations",
            "VK_KHR_ray_query",
            RT_PIPELINE,
            "VK_KHR_ray_tracing_position_fetch",
            "VK_KHR_synchronization2",
            "VK_KHR_dynamic_rendering",
            "VK_KHR_external_memory_win32",
            "VK_KHR_external_semaphore_win32");
    /** Enabled when present; none of them needs a feature switch. The NVX and KHR ones are for DLSS. */
    private static final List<String> FULL_OPTIONAL = List.of(
            "VK_EXT_memory_budget",
            "VK_AMD_buffer_marker",
            "VK_NVX_binary_import",
            "VK_NVX_image_view_handle",
            "VK_KHR_push_descriptor",
            "VK_KHR_get_memory_requirements2",
            "VK_KHR_dedicated_allocation");
    // Written as plain structures because older LWJGL versions lack some of the classes.
    private static final int FEATURES_SYNC2 = 1000314007;
    private static final int FEATURES_DYNAMIC_RENDERING = 1000044003;
    private static final int FEATURES_POSITION_FETCH = 1000481000;
    private static final int FEATURES_REORDER_NV = 1000490000;
    private static final int FEATURES_REORDER_EXT = 1000581000;
    private static final int FEATURES_MICROMAP = 1000396005;
    private static final int FEATURES_FAULT = 1000341000;
    private static final int FEATURES_PRESENT_ID = 1000294001;
    private static final int FLAG_OFFSET = 16;

    /** {sType, pNext, VkBool32...}: the layout shared by all feature structures; only the first switch is used. */
    private static long flags(MemoryStack stack, int sType, boolean first, long next) {
        long p = stack.ncalloc(8, 40, 1);
        MemoryUtil.memPutInt(p, sType);
        MemoryUtil.memPutAddress(p + 8, next);
        MemoryUtil.memPutInt(p + FLAG_OFFSET, first ? 1 : 0);
        return p;
    }

    private static boolean flag(long struct) {
        return struct != 0L && MemoryUtil.memGetInt(struct + FLAG_OFFSET) != 0;
    }

    private void createFullDevice(MemoryStack stack, ExtVkSettings settings) {
        Set<String> available = deviceExtensions(stack);
        List<String> missing = new ArrayList<>();
        for (String name : FULL_REQUIRED) {
            if (!available.contains(name)) {
                missing.add(name);
            }
        }
        boolean reorderExt = available.contains("VK_EXT_ray_tracing_invocation_reorder");
        boolean reorderNv = available.contains("VK_NV_ray_tracing_invocation_reorder");
        boolean micromaps = available.contains("VK_EXT_opacity_micromap");
        boolean fault = available.contains("VK_EXT_device_fault");
        if (!reorderExt && !reorderNv) {
            missing.add("VK_NV_ray_tracing_invocation_reorder or VK_EXT_ray_tracing_invocation_reorder");
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("missing Vulkan extensions for the full renderer: " + missing);
        }

        // Ask for everything in one go; only structures of available extensions may be in the chain.
        VkPhysicalDeviceVulkan12Features has12 = VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default();
        VkPhysicalDeviceAccelerationStructureFeaturesKHR hasAs =
                VkPhysicalDeviceAccelerationStructureFeaturesKHR.calloc(stack).sType$Default().pNext(has12.address());
        VkPhysicalDeviceRayQueryFeaturesKHR hasQuery =
                VkPhysicalDeviceRayQueryFeaturesKHR.calloc(stack).sType$Default().pNext(hasAs.address());
        VkPhysicalDeviceRayTracingPipelineFeaturesKHR hasPipeline =
                VkPhysicalDeviceRayTracingPipelineFeaturesKHR.calloc(stack).sType$Default().pNext(hasQuery.address());
        long chain = hasPipeline.address();
        long hasSync2 = chain = flags(stack, FEATURES_SYNC2, false, chain);
        long hasRendering = chain = flags(stack, FEATURES_DYNAMIC_RENDERING, false, chain);
        long hasFetch = chain = flags(stack, FEATURES_POSITION_FETCH, false, chain);
        long hasExt = 0L;
        long hasNv = 0L;
        long hasMicromaps = 0L;
        long hasFault = 0L;
        if (reorderExt) {
            hasExt = chain = flags(stack, FEATURES_REORDER_EXT, false, chain);
        }
        if (reorderNv) {
            hasNv = chain = flags(stack, FEATURES_REORDER_NV, false, chain);
        }
        if (micromaps) {
            hasMicromaps = chain = flags(stack, FEATURES_MICROMAP, false, chain);
        }
        if (fault) {
            hasFault = chain = flags(stack, FEATURES_FAULT, false, chain);
        }
        long hasPresentId = 0L;
        if (surfaceInstance && available.contains("VK_KHR_present_id")) {
            hasPresentId = chain = flags(stack, FEATURES_PRESENT_ID, false, chain);
        }
        VkPhysicalDeviceFeatures2 has = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(chain);
        VK11.vkGetPhysicalDeviceFeatures2(physical, has);

        need(missing, has.features().shaderInt64(), "shaderInt64");
        need(missing, has.features().shaderInt16(), "shaderInt16");
        need(missing, has.features().shaderStorageImageExtendedFormats(), "shaderStorageImageExtendedFormats");
        need(missing, has12.shaderFloat16(), "shaderFloat16");
        need(missing, has12.bufferDeviceAddress(), "bufferDeviceAddress");
        need(missing, has12.timelineSemaphore(), "timelineSemaphore");
        need(missing, has12.runtimeDescriptorArray(), "runtimeDescriptorArray");
        need(missing, has12.shaderSampledImageArrayNonUniformIndexing(), "shaderSampledImageArrayNonUniformIndexing");
        need(missing, has12.descriptorBindingPartiallyBound(), "descriptorBindingPartiallyBound");
        need(missing, has12.descriptorBindingSampledImageUpdateAfterBind(), "descriptorBindingSampledImageUpdateAfterBind");
        need(missing, hasAs.accelerationStructure(), "accelerationStructure");
        need(missing, hasQuery.rayQuery(), "rayQuery");
        need(missing, hasPipeline.rayTracingPipeline(), "rayTracingPipeline");
        need(missing, flag(hasSync2), "synchronization2");
        need(missing, flag(hasRendering), "dynamicRendering");
        need(missing, flag(hasFetch), "rayTracingPositionFetch");
        // Same order of preference as on the game's own device.
        String reorder = flag(hasExt) ? "EXT" : flag(hasNv) ? "NV" : null;
        need(missing, reorder != null, "rayTracingInvocationReorder (EXT or NV)");
        if (!missing.isEmpty()) {
            throw new IllegalStateException("missing Vulkan features for the full renderer: " + missing);
        }
        boolean useMicromaps = flag(hasMicromaps) && !settings.disabled("omm");
        boolean useFault = flag(hasFault);
        boolean wideLines = has.features().wideLines();

        selectQueueFamily(stack);
        selectComputeQueue(stack);
        if (surfaceInstance) {
            boolean swapchain = available.contains("VK_KHR_swapchain");
            boolean queueCanPresent = KHRWin32Surface.vkGetPhysicalDeviceWin32PresentationSupportKHR(physical, queueFamily);
            presentable = swapchain && queueCanPresent;
            presentId = presentable && flag(hasPresentId);
            lowLatency = presentId && available.contains("VK_NV_low_latency2");
            log.info("presenting: swapchain=" + swapchain + " queue can present=" + queueCanPresent + " present id=" + presentId
                    + " low latency (Reflex)=" + lowLatency);
        }

        List<String> names = new ArrayList<>(FULL_REQUIRED);
        names.add("EXT".equals(reorder) ? "VK_EXT_ray_tracing_invocation_reorder" : "VK_NV_ray_tracing_invocation_reorder");
        if (useMicromaps) {
            names.add("VK_EXT_opacity_micromap");
        }
        if (useFault) {
            names.add("VK_EXT_device_fault");
        }
        if (presentable) {
            names.add("VK_KHR_swapchain");
        }
        if (presentId) {
            names.add("VK_KHR_present_id");
        }
        if (lowLatency) {
            names.add("VK_NV_low_latency2");
        }
        for (String name : FULL_OPTIONAL) {
            boolean present = available.contains(name);
            log.info("optional " + name + "=" + present);
            if (present) {
                names.add(name);
            }
        }
        bufferMarkers = names.contains("VK_AMD_buffer_marker");
        PointerBuffer extensions = stack.mallocPointer(names.size());
        for (String name : names) {
            extensions.put(stack.UTF8(name));
        }
        extensions.flip();

        VkPhysicalDeviceVulkan12Features use12 = VkPhysicalDeviceVulkan12Features.calloc(stack).sType$Default()
                .shaderFloat16(true).bufferDeviceAddress(true).timelineSemaphore(true)
                .descriptorIndexing(has12.descriptorIndexing())
                .runtimeDescriptorArray(true).shaderSampledImageArrayNonUniformIndexing(true)
                .descriptorBindingPartiallyBound(true).descriptorBindingSampledImageUpdateAfterBind(true);
        VkPhysicalDeviceAccelerationStructureFeaturesKHR useAs = VkPhysicalDeviceAccelerationStructureFeaturesKHR
                .calloc(stack).sType$Default().accelerationStructure(true).pNext(use12.address());
        VkPhysicalDeviceRayQueryFeaturesKHR useQuery = VkPhysicalDeviceRayQueryFeaturesKHR
                .calloc(stack).sType$Default().rayQuery(true).pNext(useAs.address());
        VkPhysicalDeviceRayTracingPipelineFeaturesKHR usePipeline = VkPhysicalDeviceRayTracingPipelineFeaturesKHR
                .calloc(stack).sType$Default().rayTracingPipeline(true).pNext(useQuery.address());
        chain = flags(stack, FEATURES_SYNC2, true, usePipeline.address());
        chain = flags(stack, FEATURES_DYNAMIC_RENDERING, true, chain);
        chain = flags(stack, FEATURES_POSITION_FETCH, true, chain);
        chain = flags(stack, "EXT".equals(reorder) ? FEATURES_REORDER_EXT : FEATURES_REORDER_NV, true, chain);
        if (useMicromaps) {
            chain = flags(stack, FEATURES_MICROMAP, true, chain);
        }
        if (useFault) {
            chain = flags(stack, FEATURES_FAULT, true, chain);
        }
        if (presentId) {
            chain = flags(stack, FEATURES_PRESENT_ID, true, chain);
        }
        VkPhysicalDeviceFeatures2 use = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(chain);
        use.features().shaderInt64(true).shaderInt16(true).shaderStorageImageExtendedFormats(true).wideLines(wideLines)
                .shaderStorageImageWriteWithoutFormat(has.features().shaderStorageImageWriteWithoutFormat());

        boolean sameFamily = computeFamily == queueFamily;
        // Presenting gets a queue of its own when there is one, so that waiting for the display never holds up
        // the renderer's submits.
        int presentIndex = sameFamily ? 2 : 1;
        boolean ownPresentQueue = presentable && graphicsQueueCount(stack) > presentIndex;
        float[] priorities = sameFamily ? new float[]{1.0f, 0.5f, 1.0f} : new float[]{1.0f, 1.0f};
        int graphicsQueues = (sameFamily ? 2 : 1) + (ownPresentQueue ? 1 : 0);
        VkDeviceQueueCreateInfo.Buffer queues = VkDeviceQueueCreateInfo.calloc(sameFamily ? 1 : 2, stack);
        queues.get(0).sType$Default().queueFamilyIndex(queueFamily)
                .pQueuePriorities(stack.floats(java.util.Arrays.copyOf(priorities, graphicsQueues)));
        if (!sameFamily) {
            queues.get(1).sType$Default().queueFamilyIndex(computeFamily).pQueuePriorities(stack.floats(0.5f));
        }
        VkDeviceCreateInfo info = VkDeviceCreateInfo.calloc(stack).sType$Default()
                .pNext(use.address()).pQueueCreateInfos(queues).ppEnabledExtensionNames(extensions);
        PointerBuffer out = stack.mallocPointer(1);
        check(VK10.vkCreateDevice(physical, info, null, out), "vkCreateDevice(full)");
        device = new VkDevice(out.get(0), physical, info);
        VK10.vkGetDeviceQueue(device, queueFamily, 0, out);
        queue = new VkQueue(out.get(0), device);
        VK10.vkGetDeviceQueue(device, computeFamily, computeIndex, out);
        computeQueue = new VkQueue(out.get(0), device);
        if (ownPresentQueue) {
            VK10.vkGetDeviceQueue(device, queueFamily, presentIndex, out);
            presentQueue = new VkQueue(out.get(0), device);
        } else {
            presentQueue = queue;
        }
        if (presentable) {
            log.info("present queue: " + (ownPresentQueue ? "own (family " + queueFamily + ", index " + presentIndex + ")" : "shared with rendering"));
        }
        readProperties(stack);

        VkPhysicalDeviceProperties2 props = VkPhysicalDeviceProperties2.calloc(stack).sType$Default();
        VK11.vkGetPhysicalDeviceProperties2(physical, props);
        int sampleCounts = props.properties().limits().framebufferColorSampleCounts();
        int samples = (sampleCounts & VK10.VK_SAMPLE_COUNT_4_BIT) != 0 ? VK10.VK_SAMPLE_COUNT_4_BIT
                : (sampleCounts & VK10.VK_SAMPLE_COUNT_2_BIT) != 0 ? VK10.VK_SAMPLE_COUNT_2_BIT : VK10.VK_SAMPLE_COUNT_1_BIT;
        features = new ExtVkCore.Features(reorder, useMicromaps, wideLines,
                wideLines ? props.properties().limits().lineWidthRange(1) : 1.0f, samples,
                names.contains("VK_EXT_memory_budget"), useFault, props.properties().vendorID(),
                props.properties().driverVersion(), props.properties().deviceNameString());
        log.milestone("full ray tracing device ready: " + features + ", graphics queue family " + queueFamily
                + ", compute queue " + computeFamily + "/" + computeIndex + ", GPU progress marks=" + bufferMarkers);
    }

    private static void need(List<String> missing, boolean supported, String name) {
        if (!supported) {
            missing.add(name);
        }
    }

    /** Terrain is built on a queue of its own, preferably one that only does compute. */
    private void selectComputeQueue(MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physical, count, null);
        VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.calloc(count.get(0), stack);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physical, count, families);
        int best = Integer.MAX_VALUE;
        for (int i = 0; i < families.capacity(); i++) {
            int flags = families.get(i).queueFlags();
            int taken = i == queueFamily ? 1 : 0;
            if ((flags & VK10.VK_QUEUE_COMPUTE_BIT) == 0 || families.get(i).queueCount() <= taken) {
                continue;
            }
            int score = ((flags & VK10.VK_QUEUE_GRAPHICS_BIT) != 0 ? 1000 : 0) + Integer.bitCount(flags) * 10;
            if (score < best) {
                best = score;
                computeFamily = i;
                computeIndex = taken;
            }
        }
        if (computeFamily < 0) {
            throw new IllegalStateException("the GPU has no second queue for building terrain");
        }
    }

    private int graphicsQueueCount(MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physical, count, null);
        VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.calloc(count.get(0), stack);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physical, count, families);
        return families.get(queueFamily).queueCount();
    }

    private void selectQueueFamily(MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physical, count, null);
        VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.calloc(count.get(0), stack);
        VK10.vkGetPhysicalDeviceQueueFamilyProperties(physical, count, families);
        int wanted = VK10.VK_QUEUE_GRAPHICS_BIT | VK10.VK_QUEUE_COMPUTE_BIT;
        for (int i = 0; i < families.capacity(); i++) {
            if ((families.get(i).queueFlags() & wanted) == wanted) {
                queueFamily = i;
                timestamps = families.get(i).timestampValidBits() > 0;
                return;
            }
        }
        throw new IllegalStateException("no graphics and compute queue");
    }

    private static boolean hasValidationLayer(MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        check(VK10.vkEnumerateInstanceLayerProperties(count, null), "vkEnumerateInstanceLayerProperties(count)");
        VkLayerProperties.Buffer layers = VkLayerProperties.calloc(count.get(0));
        try {
            check(VK10.vkEnumerateInstanceLayerProperties(count, layers), "vkEnumerateInstanceLayerProperties");
            for (VkLayerProperties layer : layers) {
                if (VALIDATION_LAYER.equals(layer.layerNameString())) {
                    return true;
                }
            }
            return false;
        } finally {
            layers.free();
        }
    }

    private static Set<String> instanceExtensions(MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        check(VK10.vkEnumerateInstanceExtensionProperties((ByteBuffer) null, count, null), "instance extensions(count)");
        VkExtensionProperties.Buffer list = VkExtensionProperties.calloc(count.get(0));
        try {
            check(VK10.vkEnumerateInstanceExtensionProperties((ByteBuffer) null, count, list), "instance extensions");
            return names(list);
        } finally {
            list.free();
        }
    }

    private Set<String> deviceExtensions(MemoryStack stack) {
        IntBuffer count = stack.mallocInt(1);
        check(VK10.vkEnumerateDeviceExtensionProperties(physical, (ByteBuffer) null, count, null), "device extensions(count)");
        // Too large for the thread's memory stack on current drivers.
        VkExtensionProperties.Buffer list = VkExtensionProperties.calloc(count.get(0));
        try {
            check(VK10.vkEnumerateDeviceExtensionProperties(physical, (ByteBuffer) null, count, list), "device extensions");
            return names(list);
        } finally {
            list.free();
        }
    }

    private static Set<String> names(VkExtensionProperties.Buffer list) {
        Set<String> names = new TreeSet<>();
        for (VkExtensionProperties extension : list) {
            names.add(extension.extensionNameString());
        }
        return names;
    }

    private static byte[] bytes(ByteBuffer buffer) {
        byte[] result = new byte[buffer.remaining()];
        buffer.duplicate().get(result);
        return result;
    }

    private static String version(int v) {
        return VK10.VK_VERSION_MAJOR(v) + "." + VK10.VK_VERSION_MINOR(v) + "." + VK10.VK_VERSION_PATCH(v);
    }

    VkDevice vk() {
        return device;
    }

    VkInstance instance() {
        return instance;
    }

    boolean presentable() {
        return presentable;
    }

    boolean lowLatency() {
        return lowLatency;
    }

    VkQueue presentQueue() {
        return presentQueue;
    }

    boolean presentId() {
        return presentId;
    }

    VkPhysicalDevice physical() {
        return physical;
    }

    VkQueue queue() {
        return queue;
    }

    int queueFamily() {
        return queueFamily;
    }

    VkQueue computeQueue() {
        return computeQueue;
    }

    int computeFamily() {
        return computeFamily;
    }

    ExtVkCore.Features features() {
        return features;
    }

    boolean bufferMarkers() {
        return bufferMarkers;
    }

    int scratchAlignment() {
        return scratchAlignment;
    }

    boolean timestamps() {
        return timestamps;
    }

    float timestampPeriod() {
        return timestampPeriod;
    }

    int memoryType(int allowedBits, int flags) {
        for (int i = 0; i < memoryTypeFlags.length; i++) {
            if ((allowedBits & 1 << i) != 0 && (memoryTypeFlags[i] & flags) == flags) {
                return i;
            }
        }
        throw new IllegalStateException("no memory type for bits 0x" + Integer.toHexString(allowedBits)
                + " with flags " + flags + " in " + Arrays.toString(memoryTypeFlags));
    }

    void trackMemory(long delta) {
        allocatedBytes += delta;
    }

    long allocatedBytes() {
        return allocatedBytes;
    }

    /** The GPU may still be working for this device, so {@link #destroy} must leave it to the driver. */
    void abandon() {
        abandoned = true;
    }

    /** Everything created from this device must already be destroyed and idle. */
    void destroy() {
        if (abandoned) {
            return;
        }
        if (device != null) {
            VK10.vkDestroyDevice(device, null);
            device = null;
        }
        if (debugMessenger != 0L) {
            vkDestroyDebugUtilsMessengerEXT(instance, debugMessenger, null);
            debugMessenger = 0L;
        }
        if (instance != null) {
            VK10.vkDestroyInstance(instance, null);
            instance = null;
        }
        if (debugCallback != null) {
            debugCallback.free();
            debugCallback = null;
        }
    }

    static void check(int result, String what) {
        if (result != VK10.VK_SUCCESS) {
            throw new ExtVkException(what, result);
        }
    }
}
