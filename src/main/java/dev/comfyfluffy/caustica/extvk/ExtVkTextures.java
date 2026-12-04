package dev.comfyfluffy.caustica.extvk;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Vulkan copies of the game's OpenGL textures. An ordinary OpenGL texture cannot be shared, so each one that the
 * ray tracer asks for gets a shared twin, filled by OpenGL blits.
 *
 * <p>OpenGL does not tell when a texture changes, therefore:
 * <ul>
 *   <li>large textures (the animated atlases) are refreshed every game tick;</li>
 *   <li>new textures are copied again shortly after they appear, because uploads can arrive late;</li>
 *   <li>all others take turns, so a changed skin or map shows up within a few seconds.</li>
 * </ul>
 *
 * <p>Copies cannot collide with the GPU reading: at the end of every frame OpenGL waits for Vulkan, and copies
 * come later in the same OpenGL command stream (see {@link ExtVkCore}).
 */
final class ExtVkTextures {
    private static final int HOT_PIXELS = 1024 * 1024;
    private static final int TURNS_PER_FRAME = 2;
    private static final long[] EARLY_REFRESH = {2, 10, 60, 300};
    /** Frames between a texture being closed by the game and its twin being freed. */
    private static final long RETIRE_FRAMES = 600;

    private static final class Mirror {
        final Object source;
        final int glSource;
        final ExtVkShared.Image image;
        final long created;
        final boolean hot;
        final String label;
        boolean initialised; // in GENERAL layout
        boolean filled;
        boolean broken; // cannot be copied; keeps whatever it contains
        int earlyDone;
        long retireAt = Long.MAX_VALUE;

        Mirror(Object source, String label, int glSource, ExtVkShared.Image image, long created) {
            this.source = source;
            this.label = label;
            this.glSource = glSource;
            this.image = image;
            this.created = created;
            hot = (long) image.width * image.height >= HOT_PIXELS;
        }
    }

    private final ExtVkDevice device;
    private final ExtVkLog log;
    private final ExtVkMonitor monitor;
    private final boolean animated;
    private final Map<Object, Mirror> mirrors = new IdentityHashMap<>();
    private final Map<Object, String> failed = new IdentityHashMap<>();
    private final List<Mirror> order = new ArrayList<>();
    private final List<Mirror> fresh = new ArrayList<>();
    private int turn;
    private int readFramebuffer;
    private int drawFramebuffer;
    private boolean verified;
    private long bytes;
    private long copies;
    private int lastCopied;

    ExtVkTextures(ExtVkDevice device, ExtVkLog log, ExtVkMonitor monitor, boolean animated) {
        this.device = device;
        this.log = log;
        this.monitor = monitor;
        this.animated = animated;
        readFramebuffer = GL30.glGenFramebuffers();
        drawFramebuffer = GL30.glGenFramebuffers();
        monitor.gauge("textures", () -> order.size() + " shared, " + (bytes >> 20) + " MiB, " + copies + " copies in total, "
                + lastCopied + " in the last frame, " + failed.size() + " failed");
    }

    /**
     * The view of the twin of {@code source}, created on first use, or 0 if it cannot be shared. The content
     * arrives before the GPU starts on the current frame.
     */
    long view(Object source, String label, int glTexture, int width, int height, int mips, long frame) {
        Mirror mirror = mirrors.get(source);
        if (mirror != null) {
            return mirror.image.view();
        }
        if (failed.containsKey(source)) {
            return 0L;
        }
        try {
            ExtVkGl.drainErrors(log, "before sharing a texture");
            ExtVkShared.Image image = new ExtVkShared.Image(device, width, height, mips, null);
            mirror = new Mirror(source, label, glTexture, image, frame);
            mirrors.put(source, mirror);
            order.add(mirror);
            fresh.add(mirror);
            bytes += image.bytes();
            if (order.size() <= 32 || mirror.hot) {
                log.info("shared texture #" + order.size() + ": " + label + " " + width + "x" + height + ", " + mips + " mips, "
                        + (image.bytes() >> 10) + " KiB" + (mirror.hot ? ", refreshed every tick" : ""));
            }
            return image.view();
        } catch (Throwable t) {
            // One odd texture must not stop the renderer: the caller falls back to its default texture.
            failed.put(source, String.valueOf(t));
            monitor.error(ExtVkMonitor.Module.TEXTURES, "cannot share " + label + " (" + width + "x" + height + ", " + mips + " mips)", t);
            return 0L;
        }
    }

    /** Images that still need their first layout transition; must happen before OpenGL writes to them. */
    List<ExtVkShared.Image> takeUninitialised() {
        List<ExtVkShared.Image> images = new ArrayList<>(fresh.size());
        for (Mirror mirror : fresh) {
            images.add(mirror.image);
            mirror.initialised = true;
        }
        fresh.clear();
        return images;
    }

    /**
     * Copies whatever is due and adds the OpenGL names of the written twins to {@code written}. Textures the
     * game has closed are skipped: their OpenGL names are invalid, or already belong to another texture.
     */
    void refresh(long frame, boolean newTick, List<Integer> written, Predicate<Object> closedByGame) {
        int before = written.size();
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
            for (int i = 0; i < order.size(); i++) {
                Mirror m = order.get(i);
                if (!m.initialised || m.broken || m.retireAt != Long.MAX_VALUE) {
                    continue;
                }
                boolean early = m.earlyDone < EARLY_REFRESH.length && frame - m.created >= EARLY_REFRESH[m.earlyDone];
                if (early) {
                    m.earlyDone++;
                }
                if ((!m.filled || early || (m.hot && newTick && animated)) && !closedByGame.test(m.source)) {
                    copy(m, written);
                }
            }
            for (int i = 0; i < TURNS_PER_FRAME && !order.isEmpty(); i++) {
                turn = (turn + 1) % order.size();
                Mirror m = order.get(turn);
                if (m.initialised && !m.broken && !m.hot && m.retireAt == Long.MAX_VALUE && !written.contains(m.image.glTexture())
                        && !closedByGame.test(m.source)) {
                    copy(m, written);
                }
            }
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
        lastCopied = written.size() - before;
    }

    private void copy(Mirror m, List<Integer> written) {
        boolean first = !m.filled;
        m.filled = true; // also after a failure, so that it is not retried every frame
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFramebuffer);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
        for (int level = 0; level < m.image.mips; level++) {
            GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, m.glSource, level);
            GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, m.image.glTexture(), level);
            if (first) {
                int read = GL30.glCheckFramebufferStatus(GL30.GL_READ_FRAMEBUFFER);
                int draw = GL30.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER);
                if (read != GL30.GL_FRAMEBUFFER_COMPLETE || draw != GL30.GL_FRAMEBUFFER_COMPLETE) {
                    m.broken = true;
                    monitor.error(ExtVkMonitor.Module.TEXTURES, "cannot copy texture " + m.glSource + " level " + level
                            + " (read 0x" + Integer.toHexString(read) + ", draw 0x" + Integer.toHexString(draw) + ")", null);
                    break;
                }
            }
            int w = Math.max(1, m.image.width >> level);
            int h = Math.max(1, m.image.height >> level);
            GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        }
        GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, 0, 0);
        GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, 0, 0);
        copies++;
        written.add(m.image.glTexture()); // even if it failed: Vulkan still has to take it over
        if (first) {
            int error = GL11.glGetError();
            if (error != GL11.GL_NO_ERROR) {
                m.broken = true;
                monitor.error(ExtVkMonitor.Module.TEXTURES, "OpenGL error 0x" + Integer.toHexString(error) + " while copying texture "
                        + m.glSource + " (" + m.image.width + "x" + m.image.height + ")", null);
            }
        }
    }

    /**
     * The first large texture is compared pixel by pixel at a few places: OpenGL original against what Vulkan
     * sees. Returns the image to check once, else null.
     */
    Check takeCheck(Predicate<Object> closedByGame) {
        if (verified) {
            return null;
        }
        for (Mirror m : order) {
            if (m.hot && m.filled && !m.broken && m.earlyDone > 0 && !closedByGame.test(m.source)) {
                verified = true;
                return new Check(m.image, m.glSource);
            }
        }
        return null;
    }

    record Check(ExtVkShared.Image image, int glSource) {
    }

    /** Frees twins of textures the game has closed, long after the GPU stopped using them. */
    void sweep(long frame, Predicate<Object> closedByGame) {
        failed.keySet().removeIf(closedByGame);
        Iterator<Mirror> iterator = order.iterator();
        while (iterator.hasNext()) {
            Mirror m = iterator.next();
            if (m.retireAt == Long.MAX_VALUE) {
                if (closedByGame.test(m.source)) {
                    m.retireAt = frame + RETIRE_FRAMES;
                    mirrors.remove(m.source);
                    fresh.remove(m);
                }
            } else if (frame >= m.retireAt) {
                iterator.remove();
                bytes -= m.image.bytes();
                m.image.destroy();
            }
        }
    }

    void destroy() {
        for (Mirror m : order) {
            m.image.destroy();
        }
        order.clear();
        mirrors.clear();
        fresh.clear();
        failed.clear();
        if (readFramebuffer != 0) {
            GL30.glDeleteFramebuffers(readFramebuffer);
            GL30.glDeleteFramebuffers(drawFramebuffer);
            readFramebuffer = drawFramebuffer = 0;
        }
    }
}
