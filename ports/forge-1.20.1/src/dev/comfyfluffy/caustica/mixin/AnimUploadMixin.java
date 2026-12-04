package dev.comfyfluffy.caustica.mixin;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import dev.comfyfluffy.caustica.forge.AnimUploads;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * See AnimUploads: during the atlas animation tick, NativeImage uploads are queued from a pixel buffer.
 * SRG names (left out of the name conversion in build.py): m_85090_ = _upload.
 */
@Mixin(NativeImage.class)
abstract class AnimUploadMixin {
    @Inject(method = "m_85090_(IIIIIIIZZZZ)V", at = @At("HEAD"), remap = false, require = 0)
    private void caustica$args(int level, int x, int y, int skipPixels, int skipRows, int w, int h, boolean blur,
                               boolean clamp, boolean mipmap, boolean autoClose, CallbackInfo ci) {
        if (AnimUploads.inTick()) {
            AnimUploads.uploadArgs(skipPixels, skipRows);
        }
    }

    @Redirect(method = "m_85090_(IIIIIIIZZZZ)V", remap = false, require = 0,
            at = @At(value = "INVOKE", remap = false,
                    target = "Lcom/mojang/blaze3d/platform/GlStateManager;_texSubImage2D(IIIIIIIIJ)V"))
    private void caustica$texSubImage(int target, int level, int x, int y, int w, int h, int format, int type, long pixels) {
        if (!AnimUploads.inTick()) {
            GlStateManager._texSubImage2D(target, level, x, y, w, h, format, type, pixels);
            return;
        }
        NativeImage image = (NativeImage) (Object) this;
        AnimUploads.texSubImage(target, level, x, y, w, h, format, type, pixels, image.getWidth(), image.getHeight(),
                image.format().components());
    }
}
