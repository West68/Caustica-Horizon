package dev.comfyfluffy.caustica.legacy;

/** Two floats in a long, u in the upper half, like the class of this name in newer game versions. */
public final class UVPair {
    private UVPair() {
    }

    public static long pack(float u, float v) {
        return (long) Float.floatToIntBits(u) << 32 | Float.floatToIntBits(v) & 0xFFFFFFFFL;
    }

    public static float unpackU(long packed) {
        return Float.intBitsToFloat((int) (packed >>> 32));
    }

    public static float unpackV(long packed) {
        return Float.intBitsToFloat((int) packed);
    }
}
