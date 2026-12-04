package dev.comfyfluffy.caustica.mixin;

import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Only for the fallback of Vulkan presenting: the game's window handle is replaced by a normal OpenGL one. */
@Mixin(Window.class)
public interface WindowAccessor {
    @Mutable
    @Accessor("window")
    void caustica$setWindow(long window);
}
