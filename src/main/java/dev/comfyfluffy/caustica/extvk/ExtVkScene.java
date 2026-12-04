package dev.comfyfluffy.caustica.extvk;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureCreateInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureDeviceAddressInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkAccelerationStructureInstanceKHR;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkSubmitInfo;

import java.nio.LongBuffer;

import static dev.comfyfluffy.caustica.extvk.ExtVkDevice.check;
import static org.lwjgl.vulkan.KHRAccelerationStructure.*;

/**
 * One mesh on the GPU with its acceleration structures. Building runs on the GPU while the previous scene keeps
 * being shown, so a rebuild never stalls the game.
 */
final class ExtVkScene {
    private static final int BUILD_INPUT = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR
            | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
    private static final int AS_STORAGE = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR
            | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
    private static final int SCRATCH = VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

    final int originX;
    final int originY;
    final int originZ;
    final int triangles;

    private final ExtVkDevice device;
    private final long commandPool;
    private ExtVkBuffer vertices;
    private ExtVkBuffer materials;
    private ExtVkBuffer blasBuffer;
    private ExtVkBuffer tlasBuffer;
    private ExtVkBuffer instance;
    // Only needed until the build has finished.
    private ExtVkBuffer staging;
    private ExtVkBuffer scratch;
    private long blas;
    private long tlas;
    private long fence;
    private VkCommandBuffer commands;
    private boolean submitted;
    private boolean ready;

    ExtVkScene(ExtVkDevice device, long commandPool, ExtVkMesh mesh) {
        this.device = device;
        this.commandPool = commandPool;
        originX = mesh.originX;
        originY = mesh.originY;
        originZ = mesh.originZ;
        triangles = mesh.triangleCount();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            build(stack, mesh);
        } catch (Throwable t) {
            destroy();
            throw t;
        }
    }

    private void build(MemoryStack stack, ExtVkMesh mesh) {
        long vertexBytes = (long) mesh.positions.length * Float.BYTES;
        long materialBytes = (long) mesh.materials.length * Integer.BYTES;
        staging = new ExtVkBuffer(device, vertexBytes + materialBytes, VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                ExtVkBuffer.HOST, "scene staging");
        MemoryUtil.memFloatBuffer(staging.mapped(), mesh.positions.length).put(mesh.positions);
        MemoryUtil.memIntBuffer(staging.mapped() + vertexBytes, mesh.materials.length).put(mesh.materials);
        vertices = new ExtVkBuffer(device, vertexBytes, BUILD_INPUT | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                ExtVkBuffer.DEVICE_LOCAL, "scene vertices");
        materials = new ExtVkBuffer(device, materialBytes,
                VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT,
                ExtVkBuffer.DEVICE_LOCAL, "scene materials");

        VkAccelerationStructureGeometryKHR.Buffer triangleGeometry = VkAccelerationStructureGeometryKHR.calloc(1, stack);
        triangleGeometry.get(0).sType$Default().geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
                .flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
        triangleGeometry.get(0).geometry().triangles().sType$Default()
                .vertexFormat(VK10.VK_FORMAT_R32G32B32_SFLOAT)
                .vertexStride(3L * Float.BYTES)
                .maxVertex(triangles * 3 - 1)
                .indexType(VK_INDEX_TYPE_NONE_KHR);
        triangleGeometry.get(0).geometry().triangles().vertexData().deviceAddress(vertices.address());
        VkAccelerationStructureBuildGeometryInfoKHR.Buffer blasInfo = buildInfo(stack,
                VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR, triangleGeometry);
        VkAccelerationStructureBuildSizesInfoKHR blasSizes = sizes(stack, blasInfo, triangles);
        blasBuffer = new ExtVkBuffer(device, blasSizes.accelerationStructureSize(), AS_STORAGE, ExtVkBuffer.DEVICE_LOCAL, "BLAS");
        blas = createStructure(stack, blasBuffer, blasSizes.accelerationStructureSize(),
                VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR);

        instance = new ExtVkBuffer(device, VkAccelerationStructureInstanceKHR.SIZEOF, BUILD_INPUT, ExtVkBuffer.HOST, "TLAS instance");
        long blasAddress = vkGetAccelerationStructureDeviceAddressKHR(device.vk(),
                VkAccelerationStructureDeviceAddressInfoKHR.calloc(stack).sType$Default().accelerationStructure(blas));
        VkAccelerationStructureInstanceKHR entry = VkAccelerationStructureInstanceKHR.calloc(stack)
                .mask(0xFF)
                .flags(VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR)
                .accelerationStructureReference(blasAddress);
        entry.transform().matrix(stack.floats(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0));
        MemoryUtil.memCopy(entry.address(), instance.mapped(), VkAccelerationStructureInstanceKHR.SIZEOF);

        VkAccelerationStructureGeometryKHR.Buffer instanceGeometry = VkAccelerationStructureGeometryKHR.calloc(1, stack);
        instanceGeometry.get(0).sType$Default().geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR)
                .flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
        instanceGeometry.get(0).geometry().instances().sType$Default().arrayOfPointers(false);
        instanceGeometry.get(0).geometry().instances().data().deviceAddress(instance.address());
        VkAccelerationStructureBuildGeometryInfoKHR.Buffer tlasInfo = buildInfo(stack,
                VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR, instanceGeometry);
        VkAccelerationStructureBuildSizesInfoKHR tlasSizes = sizes(stack, tlasInfo, 1);
        tlasBuffer = new ExtVkBuffer(device, tlasSizes.accelerationStructureSize(), AS_STORAGE, ExtVkBuffer.DEVICE_LOCAL, "TLAS");
        tlas = createStructure(stack, tlasBuffer, tlasSizes.accelerationStructureSize(),
                VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR);

        // Both builds share the scratch memory; the barrier between them makes that safe.
        long align = device.scratchAlignment();
        scratch = new ExtVkBuffer(device, Math.max(blasSizes.buildScratchSize(), tlasSizes.buildScratchSize()) + align,
                SCRATCH, ExtVkBuffer.DEVICE_LOCAL, "scratch");
        long scratchAddress = (scratch.address() + align - 1) / align * align;
        blasInfo.get(0).dstAccelerationStructure(blas).scratchData().deviceAddress(scratchAddress);
        tlasInfo.get(0).dstAccelerationStructure(tlas).scratchData().deviceAddress(scratchAddress);

        submitBuild(stack, vertexBytes, materialBytes, blasInfo, tlasInfo);
    }

    private void submitBuild(MemoryStack stack, long vertexBytes, long materialBytes,
                        VkAccelerationStructureBuildGeometryInfoKHR.Buffer blasInfo,
                        VkAccelerationStructureBuildGeometryInfoKHR.Buffer tlasInfo) {
        PointerBuffer pointer = stack.mallocPointer(1);
        check(VK10.vkAllocateCommandBuffers(device.vk(), VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                .commandPool(commandPool).level(VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1), pointer),
                "vkAllocateCommandBuffers(scene)");
        commands = new VkCommandBuffer(pointer.get(0), device.vk());
        check(VK10.vkBeginCommandBuffer(commands, VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                .flags(VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)), "vkBeginCommandBuffer(scene)");

        VkBufferCopy.Buffer copy = VkBufferCopy.calloc(1, stack);
        copy.get(0).srcOffset(0).dstOffset(0).size(vertexBytes);
        VK10.vkCmdCopyBuffer(commands, staging.handle(), vertices.handle(), copy);
        copy.get(0).srcOffset(vertexBytes).dstOffset(0).size(materialBytes);
        VK10.vkCmdCopyBuffer(commands, staging.handle(), materials.handle(), copy);
        barrier(stack, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT, VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR | VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK10.VK_ACCESS_SHADER_READ_BIT);

        vkCmdBuildAccelerationStructuresKHR(commands, blasInfo, range(stack, triangles));
        barrier(stack, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR,
                VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
                VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR);
        vkCmdBuildAccelerationStructuresKHR(commands, tlasInfo, range(stack, 1));
        barrier(stack, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR,
                VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR);
        check(VK10.vkEndCommandBuffer(commands), "vkEndCommandBuffer(scene)");

        LongBuffer out = stack.mallocLong(1);
        check(VK10.vkCreateFence(device.vk(), VkFenceCreateInfo.calloc(stack).sType$Default(), null, out), "vkCreateFence(scene)");
        fence = out.get(0);
        check(VK10.vkQueueSubmit(device.queue(), VkSubmitInfo.calloc(stack).sType$Default()
                .pCommandBuffers(stack.pointers(commands)), fence), "vkQueueSubmit(scene build)");
        submitted = true;
    }

    private static VkAccelerationStructureBuildGeometryInfoKHR.Buffer buildInfo(
            MemoryStack stack, int type, VkAccelerationStructureGeometryKHR.Buffer geometry) {
        VkAccelerationStructureBuildGeometryInfoKHR.Buffer info = VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack);
        info.get(0).sType$Default().type(type)
                .flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
                .mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
                .geometryCount(1).pGeometries(geometry);
        return info;
    }

    private VkAccelerationStructureBuildSizesInfoKHR sizes(
            MemoryStack stack, VkAccelerationStructureBuildGeometryInfoKHR.Buffer info, int primitives) {
        VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
        vkGetAccelerationStructureBuildSizesKHR(device.vk(), VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR,
                info.get(0), stack.ints(primitives), sizes);
        return sizes;
    }

    private static PointerBuffer range(MemoryStack stack, int primitives) {
        VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack);
        range.get(0).primitiveCount(primitives);
        return stack.pointers(range.address());
    }

    private long createStructure(MemoryStack stack, ExtVkBuffer buffer, long size, int type) {
        LongBuffer out = stack.mallocLong(1);
        check(vkCreateAccelerationStructureKHR(device.vk(), VkAccelerationStructureCreateInfoKHR.calloc(stack).sType$Default()
                .buffer(buffer.handle()).size(size).type(type), null, out), "vkCreateAccelerationStructureKHR");
        return out.get(0);
    }

    private void barrier(MemoryStack stack, int srcStage, int srcAccess, int dstStage, int dstAccess) {
        VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default().srcAccessMask(srcAccess).dstAccessMask(dstAccess);
        VK10.vkCmdPipelineBarrier(commands, srcStage, dstStage, 0, barrier, null, null);
    }

    /** True once the GPU has finished building; never waits. */
    boolean pollReady() {
        if (ready) {
            return true;
        }
        int status = VK10.vkGetFenceStatus(device.vk(), fence);
        if (status == VK10.VK_NOT_READY) {
            return false;
        }
        check(status, "scene build");
        ready = true;
        releaseBuildObjects();
        return true;
    }

    private void releaseBuildObjects() {
        if (commands != null) {
            VK10.vkFreeCommandBuffers(device.vk(), commandPool, commands);
            commands = null;
        }
        if (fence != 0L) {
            VK10.vkDestroyFence(device.vk(), fence, null);
            fence = 0L;
        }
        if (staging != null) {
            staging.destroy();
            staging = null;
        }
        if (scratch != null) {
            scratch.destroy();
            scratch = null;
        }
        submitted = false;
    }

    long tlas() {
        return tlas;
    }

    long materialBuffer() {
        return materials.handle();
    }

    /** True while the GPU may still be building; such a scene must not be destroyed. */
    boolean building() {
        return submitted && !ready && VK10.vkGetFenceStatus(device.vk(), fence) == VK10.VK_NOT_READY;
    }

    /** The GPU must no longer use this scene. */
    void destroy() {
        releaseBuildObjects();
        if (tlas != 0L) {
            vkDestroyAccelerationStructureKHR(device.vk(), tlas, null);
            tlas = 0L;
        }
        if (blas != 0L) {
            vkDestroyAccelerationStructureKHR(device.vk(), blas, null);
            blas = 0L;
        }
        ExtVkBuffer[] buffers = {tlasBuffer, instance, blasBuffer, materials, vertices};
        tlasBuffer = instance = blasBuffer = materials = vertices = null;
        for (ExtVkBuffer buffer : buffers) {
            if (buffer != null) {
                buffer.destroy();
            }
        }
    }
}
