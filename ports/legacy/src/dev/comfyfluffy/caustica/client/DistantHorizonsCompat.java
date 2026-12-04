package dev.comfyfluffy.caustica.client;

import dev.comfyfluffy.caustica.rt.RtContext;
import dev.comfyfluffy.caustica.rt.gen.WorldPushData.Int4;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Distant Horizons is not supported here yet. */
public final class DistantHorizonsCompat {
    private static final Matrix4f IDENTITY = new Matrix4f();
    private static final Int4 NONE = new Int4(0, 0, 0, 0);

    private DistantHorizonsCompat() {
    }

    public static String shaderVariant(String base) {
        return base;
    }

    public static Matrix4fc viewProjection() {
        return IDENTITY;
    }

    public static Matrix4fc inverseViewProjection() {
        return IDENTITY;
    }

    public static Int4 textures() {
        return NONE;
    }

    public static void prepare(RtContext ctx, Matrix4fc projection, Matrix4fc view, Object... rest) {
    }
}
