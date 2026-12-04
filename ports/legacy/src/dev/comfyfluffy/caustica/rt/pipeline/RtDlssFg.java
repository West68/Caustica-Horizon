package dev.comfyfluffy.caustica.rt.pipeline;

/** Frame generation needs the game's swapchain, which is OpenGL here. */
public final class RtDlssFg {
    private RtDlssFg() {
    }

    public static boolean enabled() {
        return false;
    }
}
