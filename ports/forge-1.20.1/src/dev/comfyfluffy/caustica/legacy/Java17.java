package dev.comfyfluffy.caustica.legacy;

/** What Java 20 and 21 added and the renderer uses, with the same results. */
public final class Java17 {
    private Java17() {
    }

    public static int clamp(long value, int min, int max) {
        check(min <= max);
        return (int) Math.min(max, Math.max(value, min));
    }

    public static long clamp(long value, long min, long max) {
        check(min <= max);
        return Math.min(max, Math.max(value, min));
    }

    public static double clamp(double value, double min, double max) {
        check(Double.compare(min, max) <= 0 && !Double.isNaN(max));
        return Math.min(max, Math.max(value, min));
    }

    public static float clamp(float value, float min, float max) {
        check(Float.compare(min, max) <= 0 && !Float.isNaN(max));
        return Math.min(max, Math.max(value, min));
    }

    private static void check(boolean ordered) {
        if (!ordered) {
            throw new IllegalArgumentException("the lower limit is above the upper one");
        }
    }

    public static float float16ToFloat(short half) {
        int sign = (half & 0x8000) << 16;
        int exponent = half >> 10 & 0x1F;
        int mantissa = half & 0x3FF;
        if (exponent == 0) {
            float small = mantissa * 0x1p-24f;
            return sign != 0 ? -small : small;
        }
        if (exponent == 31) {
            return Float.intBitsToFloat(sign | 0x7F800000 | mantissa << 13);
        }
        return Float.intBitsToFloat(sign | exponent + 112 << 23 | mantissa << 13);
    }

    /** Rounds to the nearest value, and to the even one when two are equally near. */
    public static short floatToFloat16(float value) {
        int bits = Float.floatToRawIntBits(value);
        int sign = bits >>> 16 & 0x8000;
        int magnitude = bits & 0x7FFFFFFF;
        if (magnitude > 0x7F800000) { // not a number: keep what fits of its payload
            int payload = magnitude & 0x7FFFFF;
            return (short) (sign | 0x7C00 | payload >> 13 | payload >> 4 & 0x1FF | payload & 0xF);
        }
        if (magnitude >= 0x477FF000) { // rounds to infinity
            return (short) (sign | 0x7C00);
        }
        if (magnitude < 0x38800000) { // becomes a small value without its own exponent
            return (short) (sign | (int) Math.rint((double) Math.abs(value) * 0x1p24));
        }
        int shifted = magnitude - 0x38000000;
        int half = shifted >> 13;
        int rest = shifted & 0x1FFF;
        if (rest > 0x1000 || rest == 0x1000 && (half & 1) != 0) {
            half++;
        }
        return (short) (sign | half);
    }
}
