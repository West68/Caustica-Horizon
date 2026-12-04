package dev.comfyfluffy.caustica.rt;

/** A separate interface layer is only needed for HDR and frame generation, which are off here. */
public final class RtUiOverlay {
    private RtUiOverlay() {
    }

    public static boolean redirectGui() {
        return false;
    }

    public static boolean populatedThisFrame() {
        return false;
    }

    public static long overlayColorView() {
        return 0L;
    }

    public static long overlayColorImage() {
        return 0L;
    }

    public static int overlayWidth() {
        return 0;
    }

    public static int overlayHeight() {
        return 0;
    }

    public static void markConsumed() {
    }
}
