package dev.comfyfluffy.caustica.legacy;

/** Channels of a colour that is already ARGB. Pixels of game images must come from {@link LegacyGame#pixelArgb}. */
public final class ARGB {
    private ARGB() {
    }

    public static int alpha(int argb) {
        return argb >>> 24;
    }

    public static int red(int argb) {
        return argb >> 16 & 255;
    }

    public static int green(int argb) {
        return argb >> 8 & 255;
    }

    public static int blue(int argb) {
        return argb & 255;
    }

    /** Swaps red and blue; works in both directions. */
    public static int fromAbgr(int abgr) {
        return abgr & 0xFF00FF00 | (abgr & 0xFF) << 16 | abgr >> 16 & 0xFF;
    }
}
