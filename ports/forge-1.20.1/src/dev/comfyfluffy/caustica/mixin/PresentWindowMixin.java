package dev.comfyfluffy.caustica.mixin;

import com.mojang.blaze3d.platform.Window;
import dev.comfyfluffy.caustica.extvk.ExtVkWindow;
import dev.comfyfluffy.caustica.forge.PresentHooks;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Vulkan presenting (present=vulkan): the window gets no OpenGL, the game's context lives in a hidden one. */
@Mixin(Window.class)
abstract class PresentWindowMixin {
    /**
     * The last window hint (forward compatibility), right before the window is made. Not an {@code @Inject}: Mixin
     * 0.8.5 allows those in a constructor only at its end. Not the call that makes the window: Embeddium redirects it.
     */
    @Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwWindowHint(II)V", ordinal = 5))
    private void caustica$beforeWindow(int hint, int value) {
        GLFW.glfwWindowHint(hint, value);
        PresentHooks.beforeWindow();
    }

    @Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lorg/lwjgl/glfw/GLFW;glfwMakeContextCurrent(J)V"))
    private void caustica$makeContextCurrent(long window) {
        PresentHooks.makeContextCurrent((Window) (Object) this, window);
    }

    @Inject(method = "updateVsync(Z)V", at = @At("HEAD"))
    private void caustica$vsync(boolean on, CallbackInfo ci) {
        ExtVkWindow.vsync(on);
    }
}
