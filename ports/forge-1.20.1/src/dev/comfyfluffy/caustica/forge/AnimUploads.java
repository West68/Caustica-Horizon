package dev.comfyfluffy.caustica.forge;

import dev.comfyfluffy.caustica.CausticaMod;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL44;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * Animated atlas frames (TextureAtlas.cycleAnimationFrames, once per game tick) go through a persistently mapped
 * pixel buffer instead of client memory. With the ray tracer, OpenGL waits on the GPU for each Vulkan frame
 * (ExtVkCore.endFrame), and an upload from client memory into the busy block atlas made the render thread wait
 * for that frame too: below 20 frames per second every frame has a tick, CPU and GPU took turns and the frame
 * rate stayed there. From a pixel buffer the upload is only queued. Same pixels, same texture; diagnostics in the
 * status ("atlas animations"). Falls back to the game's own upload when the buffer is busy or missing.
 */
public final class AnimUploads {
    private static final int SEGMENTS = 4;
    private static final int SEGMENT = 16 << 20;

    /** Switched in the settings, effective at once. */
    static volatile boolean enabled = true;

    private static boolean inTick;
    private static boolean usable;
    private static boolean failed;
    private static int buffer;
    private static long mapped;
    private static final long[] FENCES = new long[SEGMENTS];
    private static int segment;
    private static int used;

    // the pending NativeImage._upload call (render thread only)
    private static int skipPixels;
    private static int skipRows;

    // diagnostics, per window
    private static long windowStart = System.nanoTime();
    private static int ticks;
    private static double sumMs;
    private static double maxMs;
    private static int buffered;
    private static int direct;
    private static long bytes;
    private static long tickStart;
    private static boolean gauge;
    private static volatile String text = "no ticks yet";

    private AnimUploads() {
    }

    /** TextureAtlas.cycleAnimationFrames HEAD. */
    public static void tickStart() {
        tickStart = System.nanoTime();
        if (!gauge) {
            var monitor = dev.comfyfluffy.caustica.extvk.ExtVk.monitor();
            if (monitor != null) {
                monitor.gauge("atlas animations", () -> text);
                gauge = true;
            }
        }
        inTick = false;
        if (!enabled || failed || !ExtVkBridge.tracing() || !ensure()) {
            return;
        }
        long fence = FENCES[segment];
        if (fence != 0) {
            int status = GL32.glClientWaitSync(fence, 0, 0L);
            if (status == GL32.GL_TIMEOUT_EXPIRED || status == GL32.GL_WAIT_FAILED) {
                return; // the GPU still reads this part: the game's own upload this tick
            }
            GL32.glDeleteSync(fence);
            FENCES[segment] = 0;
        }
        used = 0;
        inTick = true;
    }

    /** TextureAtlas.cycleAnimationFrames RETURN. */
    public static void tickEnd() {
        if (inTick) {
            inTick = false;
            if (used > 0) {
                FENCES[segment] = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
                segment = (segment + 1) % SEGMENTS;
            }
        }
        double ms = (System.nanoTime() - tickStart) / 1e6;
        ticks++;
        sumMs += ms;
        maxMs = Math.max(maxMs, ms);
        long now = System.nanoTime();
        if (now - windowStart > 1_000_000_000L) {
            text = String.format(Locale.ROOT, "%.2f ms per tick on the CPU, %.2f max (%d ticks/s); %d uploads queued from "
                            + "the pixel buffer (%.1f MiB), %d directly%s", sumMs / Math.max(1, ticks), maxMs, ticks, buffered,
                    bytes / 1048576.0, direct, failed ? ", pixel buffer failed" : !enabled ? ", pixel buffer off" : "");
            windowStart = now;
            ticks = 0;
            sumMs = 0;
            maxMs = 0;
            buffered = 0;
            direct = 0;
            bytes = 0;
        }
    }

    /** NativeImage._upload HEAD. */
    public static void uploadArgs(int skipPixels, int skipRows) {
        AnimUploads.skipPixels = skipPixels;
        AnimUploads.skipRows = skipRows;
    }

    /**
     * Instead of GlStateManager._texSubImage2D in NativeImage._upload; the pixel store state (row length, skip,
     * alignment) is already set for {@code pixels}.
     */
    public static void texSubImage(int target, int level, int x, int y, int w, int h, int format, int type, long pixels,
                                   int imageWidth, int imageHeight, int bytesPerPixel) {
        if (inTick && pixels != 0 && bytesPerPixel == 4 && type == GL11.GL_UNSIGNED_BYTE && w > 0 && h > 0
                && skipPixels >= 0 && skipRows >= 0 && skipPixels + w <= imageWidth && skipRows + h <= imageHeight) {
            long stride = (long) imageWidth * 4;
            long size = stride * h;
            int offset = (used + 255) & ~255;
            if (offset + size <= SEGMENT) {
                long at = (long) segment * SEGMENT + offset;
                MemoryUtil.memCopy(pixels + stride * skipRows, mapped + at, size);
                used = (int) (offset + size);
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
                GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, buffer);
                GL11.glTexSubImage2D(target, level, x, y, w, h, format, type, at);
                GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
                GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, skipRows);
                buffered++;
                bytes += size;
                return;
            }
        }
        if (inTick) {
            direct++;
        }
        com.mojang.blaze3d.platform.GlStateManager._texSubImage2D(target, level, x, y, w, h, format, type, pixels);
    }

    public static boolean inTick() {
        return inTick;
    }

    private static boolean ensure() {
        if (usable) {
            return true;
        }
        try {
            var caps = GL.getCapabilities();
            if (!caps.OpenGL44 && !caps.GL_ARB_buffer_storage) {
                failed = true;
                CausticaMod.LOGGER.info("[Caustica] atlas animations: no persistent buffers, the game uploads them itself");
                return false;
            }
            long total = (long) SEGMENTS * SEGMENT;
            buffer = GL15.glGenBuffers();
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, buffer);
            int flags = GL30.GL_MAP_WRITE_BIT | GL44.GL_MAP_PERSISTENT_BIT | GL44.GL_MAP_COHERENT_BIT;
            GL44.glBufferStorage(GL21.GL_PIXEL_UNPACK_BUFFER, total, flags);
            ByteBuffer map = GL30.glMapBufferRange(GL21.GL_PIXEL_UNPACK_BUFFER, 0, total, flags);
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            if (map == null) {
                throw new IllegalStateException("glMapBufferRange returned nothing");
            }
            mapped = MemoryUtil.memAddress(map);
            usable = true;
            CausticaMod.LOGGER.info("[Caustica] atlas animations: uploaded through a {} MiB pixel buffer", total >> 20);
            return true;
        } catch (Throwable t) {
            failed = true;
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            CausticaMod.LOGGER.warn("[Caustica] atlas animations: pixel buffer not possible, the game uploads them itself", t);
            return false;
        }
    }
}
