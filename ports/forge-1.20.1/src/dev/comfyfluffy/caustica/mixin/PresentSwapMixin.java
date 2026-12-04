package dev.comfyfluffy.caustica.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.comfyfluffy.caustica.extvk.ExtVkWindow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** The window has no OpenGL buffers to swap while Vulkan presents. */
@Mixin(RenderSystem.class)
abstract class PresentSwapMixin {
    @Redirect(method = "flipFrame(J)V", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwSwapBuffers(J)V"))
    private static void caustica$swapBuffers(long window) {
        ExtVkWindow.swapBuffers(window);
    }
}
