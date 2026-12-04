package dev.comfyfluffy.caustica.streamline;

import org.lwjgl.vulkan.KHRSwapchain;

/** See {@link StreamlineRuntime}. */
public final class StreamlineSwapchainCoordinator {
    public static final StreamlineSwapchainCoordinator INSTANCE = new StreamlineSwapchainCoordinator();

    private StreamlineSwapchainCoordinator() {
    }

    public void synchronizeRequestedState() {
    }

    public int clientImageFinalLayout() {
        return KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
    }
}
