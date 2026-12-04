package dev.comfyfluffy.caustica.mixin;

import com.mojang.blaze3d.platform.Window;
import dev.comfyfluffy.caustica.extvk.ExtVkWindow;
import dev.comfyfluffy.caustica.forge.PresentHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Vulkan presenting (present=vulkan): the window gets no OpenGL, the game's context lives in a hidden one. */
@Mixin(Window.class)
abstract class PresentWindowMixin {
    @Inject(method = "<init>", at = @At(value = "INVOKE", target = "Lnet/minecraftforge/fml/loading/ImmediateWindowHandler;"
            + "setupMinecraftWindow(Ljava/util/function/IntSupplier;Ljava/util/function/IntSupplier;Ljava/util/function/Supplier;"
            + "Ljava/util/function/LongSupplier;)J"))
    private void caustica$beforeWindow(CallbackInfo ci) {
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
