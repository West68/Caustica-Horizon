package dev.comfyfluffy.caustica.extvk;

import org.lwjgl.opengl.EXTMemoryObject;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * OpenGL side: capability checks and the copy into the game's picture. Minecraft caches OpenGL state, so every
 * binding touched here is put back. The copy is a framebuffer blit because that needs no shader, vertex array or
 * texture unit and therefore disturbs almost nothing.
 */
final class ExtVkGl {
    /** Which GPU and driver the current OpenGL context runs on. */
    record Identity(List<byte[]> devices, byte[] driver) {
        boolean matchesDevice(byte[] uuid) {
            return devices.stream().anyMatch(d -> Arrays.equals(d, uuid));
        }

        boolean matchesDriver(byte[] uuid) {
            return Arrays.equals(driver, uuid);
        }
    }

    private ExtVkGl() {
    }

    static Identity probe(ExtVkLog log) {
        log.stage("opengl-capabilities");
        GLCapabilities caps = GL.getCapabilities();
        log.info("OpenGL " + GL11.glGetString(GL11.GL_VERSION) + " on " + GL11.glGetString(GL11.GL_RENDERER));
        boolean ok = caps.OpenGL30 && caps.GL_EXT_memory_object && caps.GL_EXT_memory_object_win32
                && caps.GL_EXT_semaphore && caps.GL_EXT_semaphore_win32;
        log.info("memory_object=" + caps.GL_EXT_memory_object + " memory_object_win32=" + caps.GL_EXT_memory_object_win32
                + " semaphore=" + caps.GL_EXT_semaphore + " semaphore_win32=" + caps.GL_EXT_semaphore_win32);
        if (!ok) {
            throw new IllegalStateException("the OpenGL driver cannot share memory and semaphores with Vulkan");
        }
        drainErrors(log, "before probe");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer uuid = stack.malloc(EXTMemoryObject.GL_UUID_SIZE_EXT);
            List<byte[]> devices = new ArrayList<>();
            int count = GL11.glGetInteger(EXTMemoryObject.GL_NUM_DEVICE_UUIDS_EXT);
            for (int i = 0; i < count; i++) {
                EXTMemoryObject.glGetUnsignedBytei_vEXT(EXTMemoryObject.GL_DEVICE_UUID_EXT, i, uuid);
                devices.add(copy(uuid));
            }
            EXTMemoryObject.glGetUnsignedBytevEXT(EXTMemoryObject.GL_DRIVER_UUID_EXT, uuid);
            byte[] driver = copy(uuid);
            requireNoError("reading the GPU identity");
            if (devices.isEmpty()) {
                throw new IllegalStateException("OpenGL did not report its GPU");
            }
            return new Identity(devices, driver);
        }
    }

    private static byte[] copy(ByteBuffer buffer) {
        byte[] result = new byte[buffer.remaining()];
        buffer.duplicate().get(result);
        return result;
    }

    /** Errors left behind by the game or other mods must not be blamed on us. */
    static void drainErrors(ExtVkLog log, String when) {
        for (int i = 0; i < 16; i++) {
            int error = GL11.glGetError();
            if (error == GL11.GL_NO_ERROR) {
                return;
            }
            log.info("OpenGL error 0x" + Integer.toHexString(error) + " already pending " + when + " (not caused here)");
        }
    }

    static void requireNoError(String what) {
        int error = GL11.glGetError();
        if (error != GL11.GL_NO_ERROR) {
            throw new IllegalStateException("OpenGL error 0x" + Integer.toHexString(error) + " while " + what);
        }
    }

    static int framebufferFor(int texture) {
        int oldRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int fbo = GL30.glGenFramebuffers();
        try {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fbo);
            GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, texture, 0);
            int status = GL30.glCheckFramebufferStatus(GL30.GL_READ_FRAMEBUFFER);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                GL30.glDeleteFramebuffers(fbo);
                throw new IllegalStateException("OpenGL framebuffer incomplete: 0x" + Integer.toHexString(status));
            }
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, oldRead);
        }
        return fbo;
    }

    /**
     * Points {@code fbo} at the game's current picture. Done every frame: OpenGL reuses texture names after a
     * resize, so remembering the name is not enough to know that the attachment is still the right texture.
     */
    static void attach(int fbo, int texture, boolean verify) {
        int oldDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        try {
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, fbo);
            GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, texture, 0);
            if (verify) {
                int status = GL30.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER);
                if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                    throw new IllegalStateException("the game's picture cannot be written: 0x" + Integer.toHexString(status));
                }
            }
        } finally {
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, oldDraw);
        }
    }

    /**
     * Copies columns {@code [fromColumn, srcW)} of the traced picture over the matching part of the game's
     * picture. Row 0 of the source is the top, OpenGL counts from the bottom, hence the flip.
     */
    static void blit(int sourceFbo, int srcW, int srcH, int targetFbo, int dstW, int dstH, float from) {
        int oldRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int oldDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        boolean srgb = GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB);
        try {
            if (scissor) {
                GL11.glDisable(GL11.GL_SCISSOR_TEST); // blits are clipped by it
            }
            if (srgb) {
                GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
            }
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, sourceFbo);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, targetFbo);
            int srcX = Math.round(srcW * from);
            int dstX = Math.round(dstW * from);
            GL30.glBlitFramebuffer(srcX, 0, srcW, srcH, dstX, dstH, dstW, 0, GL11.GL_COLOR_BUFFER_BIT,
                    srcW == dstW && srcH == dstH ? GL11.GL_NEAREST : GL11.GL_LINEAR);
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, oldRead);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, oldDraw);
            if (scissor) {
                GL11.glEnable(GL11.GL_SCISSOR_TEST);
            }
            if (srgb) {
                GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB);
            }
        }
    }

    /** Copies the whole picture without flipping it; both sides store the bottom row first. */
    static void copy(int sourceFbo, int srcW, int srcH, int targetFbo, int dstW, int dstH) {
        int oldRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int oldDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        boolean srgb = GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB);
        try {
            if (scissor) {
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
            }
            if (srgb) {
                GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
            }
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, sourceFbo);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, targetFbo);
            GL30.glBlitFramebuffer(0, 0, srcW, srcH, 0, 0, dstW, dstH, GL11.GL_COLOR_BUFFER_BIT,
                    srcW == dstW && srcH == dstH ? GL11.GL_NEAREST : GL11.GL_LINEAR);
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, oldRead);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, oldDraw);
            if (scissor) {
                GL11.glEnable(GL11.GL_SCISSOR_TEST);
            }
            if (srgb) {
                GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB);
            }
        }
    }

    /** Fills a framebuffer with one colour, regardless of the game's current scissor, write mask and sRGB state. */
    static void clear(int fbo, float r, float g, float b, float a) {
        int oldDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        boolean srgb = GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer mask = stack.malloc(4);
            GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, mask);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
            GL11.glColorMask(true, true, true, true);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, fbo);
            GL30.glClearBufferfv(GL11.GL_COLOR, 0, stack.floats(r, g, b, a));
            GL11.glColorMask(mask.get(0) != 0, mask.get(1) != 0, mask.get(2) != 0, mask.get(3) != 0);
        } finally {
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, oldDraw);
            if (scissor) {
                GL11.glEnable(GL11.GL_SCISSOR_TEST);
            }
            if (srgb) {
                GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB);
            }
        }
    }

    /** Reads one pixel as 0xRRGGBBAA. This stalls the GPU and is only used by the start-up self-check. */
    static int readPixel(int fbo, int x, int y) {
        int oldRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int oldPack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fbo);
            ByteBuffer rgba = stack.calloc(4);
            GL11.glReadPixels(x, y, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, rgba);
            return (rgba.get(0) & 255) << 24 | (rgba.get(1) & 255) << 16 | (rgba.get(2) & 255) << 8 | rgba.get(3) & 255;
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, oldRead);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, oldPack);
        }
    }
}
