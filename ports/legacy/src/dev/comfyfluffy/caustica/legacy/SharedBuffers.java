package dev.comfyfluffy.caustica.legacy;

import net.minecraft.client.renderer.MultiBufferSource;

import java.util.function.Consumer;

/**
 * Lets shared code point the game's shared buffer source (Minecraft.renderBuffers().bufferSource()) at a capture
 * for a moment. A loader that can redirect it installs the hooks; elsewhere they do nothing and such geometry
 * keeps going to the screen only. Render thread only.
 */
public final class SharedBuffers {
    public static Consumer<MultiBufferSource> begin = target -> {
    };
    public static Runnable end = () -> {
    };
    /** Mods' direct OpenGL draws the loader kept this frame (Forge: forge/DirectDraws). */
    public static java.util.function.BooleanSupplier pending = () -> false;
    /** Feeds them, camera-relative, into a capture: those drawn without (true) or with the light map; returns faces. */
    public static java.util.function.ToIntBiFunction<MultiBufferSource, Boolean> replay = (target, emissive) -> 0;

    private SharedBuffers() {
    }
}
