package dev.comfyfluffy.caustica.forge;

import com.mojang.blaze3d.systems.RenderSystem;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Physics Mod (diebuddies): its pieces (block debris, dropped items, falling mobs) are drawn from its own vertex
 * arena, so the ray tracer never saw them. Two hooks feed them in:
 * <ul>
 * <li>PhysicsModUploadMixin: when a piece's mesh is packed for upload, its triangles are kept here by arena segment
 * (position, texture coordinates, colour). Physics Mod drops its own CPU copy right after.</li>
 * <li>PhysicsModRenderMixin: each frame, every piece it draws is handed to DirectDraws with the matrix it draws with,
 * and is traced like any other directly drawn geometry.</li>
 * </ul>
 * Packed vertex: x y z (float), colour (bytes r g b a), u v (float, already in the block atlas), normal (packed);
 * 28 bytes, 40 with Iris/OptiFine (two more attributes behind). Drawn as plain triangles. Any error turns this off.
 */
public final class PhysicsModCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger("Caustica");
    /** Kept vertices: x y z u v rgba(bits) per vertex. */
    static final int FLOATS = 6;
    private static final int MAX_KEPT = 50_000;

    private static final Map<Object, float[]> KEPT = Collections.synchronizedMap(new WeakHashMap<>());
    private static volatile boolean broken;
    private static int stride;
    private static boolean announced;

    private static Field models, segment, textureId, textureMatrix;
    private static Method red, green, blue;
    private static final Vector4f UV = new Vector4f();

    private PhysicsModCompat() {
    }

    /** ArenaBuffer.uploadData returned: keep what went into the segment. Any thread. */
    public static void uploaded(Object seg, ByteBuffer data) {
        if (broken || seg == null || data == null) {
            return;
        }
        try {
            int bytes = data.limit();
            int s = stride();
            if (s == 0 || bytes <= 0 || bytes % s != 0 || bytes / s % 3 != 0) {
                return; // not a mesh of pieces (or a layout this does not know)
            }
            int n = bytes / s;
            ByteBuffer b = data.duplicate().order(ByteOrder.nativeOrder());
            float[] out = new float[n * FLOATS];
            for (int i = 0, at = 0, w = 0; i < n; i++, at += s, w += FLOATS) {
                out[w] = b.getFloat(at);
                out[w + 1] = b.getFloat(at + 4);
                out[w + 2] = b.getFloat(at + 8);
                out[w + 5] = Float.intBitsToFloat(b.getInt(at + 12));
                out[w + 3] = b.getFloat(at + 16);
                out[w + 4] = b.getFloat(at + 20);
            }
            if (KEPT.size() > MAX_KEPT) {
                KEPT.clear(); // freed segments that never came back; live pieces are re-kept on their next upload
            }
            KEPT.put(seg, out);
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** MainRenderer.render, right before one piece is drawn with pose (camera rotation x piece transform). */
    public static void piece(Object entity, Matrix4f pose) {
        if (broken || entity == null || pose == null || !ExtVkBridge.tracing() || !RenderSystem.isOnRenderThread()) {
            return;
        }
        try {
            if (models == null) {
                Class<?> e = entity.getClass();
                Class<?> m = Class.forName("net.diebuddies.physics.Model", false, e.getClassLoader());
                models = e.getField("models");
                red = e.getMethod("getRed");
                green = e.getMethod("getGreen");
                blue = e.getMethod("getBlue");
                segment = m.getField("memorySegment");
                textureId = m.getField("textureID");
                textureMatrix = m.getField("textureMatrix");
            }
            if (!(models.get(entity) instanceof List<?> list) || list.isEmpty()) {
                return;
            }
            float r = (Float) red.invoke(entity), g = (Float) green.invoke(entity), b = (Float) blue.invoke(entity);
            for (Object model : list) {
                Object seg = model == null ? null : segment.get(model);
                float[] v = seg == null ? null : KEPT.get(seg);
                if (v == null) {
                    continue;
                }
                Object tm = textureMatrix.get(model);
                if (tm instanceof Matrix4fc matrix) {
                    v = withTextureMatrix(v, matrix);
                }
                DirectDraws.external(pose, v, v.length / FLOATS, textureId.getInt(model), r, g, b);
            }
            if (!announced) {
                announced = true;
                LOGGER.info("[Caustica RT] Physics Mod found: its pieces are traced");
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** Pieces with an animated or entity texture keep raw coordinates and are mapped by a texture matrix. */
    private static float[] withTextureMatrix(float[] v, Matrix4fc matrix) {
        float[] out = v.clone();
        for (int w = 0; w < out.length; w += FLOATS) {
            UV.set(out[w + 3], out[w + 4], 0f, 1f);
            matrix.transform(UV);
            out[w + 3] = UV.x;
            out[w + 4] = UV.y;
        }
        return out;
    }

    private static int stride() throws ReflectiveOperationException {
        if (stride == 0) {
            Class<?> c = Class.forName("net.diebuddies.physics.StarterClient");
            boolean extra = c.getField("iris").getBoolean(null) || c.getField("optifabric").getBoolean(null);
            stride = extra ? 40 : 28;
        }
        return stride;
    }

    private static void fail(Throwable t) {
        if (!broken) {
            broken = true;
            KEPT.clear();
            LOGGER.warn("[Caustica RT] Physics Mod pieces cannot be traced and are left to the game's own drawing", t);
        }
    }
}
