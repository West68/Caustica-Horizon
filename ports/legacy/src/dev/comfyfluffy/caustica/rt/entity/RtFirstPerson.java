package dev.comfyfluffy.caustica.rt.entity;

import net.minecraft.client.renderer.MultiBufferSource;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/**
 * The first-person hand and held items for the ray tracer (26.2's RtFirstPerson). The loader drives it: before
 * the world is traced it draws the hands into {@link #begin()}, in camera-relative world orientation, and gives
 * the projection the game draws hands with to {@link #end}. RtEntities then places them like 26.2 does.
 */
public final class RtFirstPerson {
    private static final RtEntityCapture CAPTURE = new RtEntityCapture();
    private static final RtEntityCollector COLLECTOR = new RtEntityCollector();
    private static final Matrix4f PROJECTION = new Matrix4f();
    private static boolean captured;

    private RtFirstPerson() {
    }

    /** Where the hands are drawn into; must be followed by {@link #end} or {@link #cancel}. */
    public static MultiBufferSource begin() {
        CAPTURE.reset();
        captured = false;
        COLLECTOR.begin(CAPTURE);
        return COLLECTOR;
    }

    /** {@code projection} in the renderer's depth convention (1 near, 0 far). */
    public static void end(Matrix4fc projection) {
        COLLECTOR.end();
        COLLECTOR.discard();
        PROJECTION.set(projection);
        captured = !CAPTURE.isEmpty();
    }

    public static void cancel() {
        COLLECTOR.discard();
        CAPTURE.reset();
        captured = false;
    }

    /** The hands were drawn into the ray traced picture this frame, so the game must not draw them again. */
    public static boolean captured() {
        return captured;
    }

    /** At the end of the frame. */
    public static void clear() {
        captured = false;
    }

    static boolean probe() {
        return false;
    }

    static boolean enabled() {
        return captured && RtEntities.enabled();
    }

    static RtEntityCapture capture() {
        return captured ? CAPTURE : null;
    }

    static Matrix4fc projection() {
        return captured ? PROJECTION : null;
    }

    public static void onReload() {
        cancel();
    }
}
