package dev.comfyfluffy.caustica.forge;

import dev.comfyfluffy.caustica.CausticaMod;
import java.lang.reflect.Field;

/**
 * TaCZ draws guns held in third person, on the ground and in item frames from a cached static mesh (its own VBO,
 * ExternalGunItemVboRenderer -> StaticMeshRenderer), not through the buffer source it is given, so the ray tracer
 * never saw the real gun. TaCZ itself switches that path off while DisplayItemRenderContext's depth is above zero
 * (its display cases need the plain model) and then draws the gun model through the buffers. The capture raises
 * the same depth, so the gun enters the scene as an ordinary model. The game's own frame is not affected.
 */
final class TaczStaticGuns {
    private static Field depth;
    private static boolean looked;

    private TaczStaticGuns() {
    }

    /** True when the depth was raised and lower() must follow. */
    static boolean raise() {
        Field f = field();
        if (f == null) return false;
        try {
            f.setInt(null, f.getInt(null) + 1);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            depth = null;
            CausticaMod.LOGGER.warn("[Caustica RT] TaCZ static gun switch failed; guns stay as TaCZ draws them", e);
            return false;
        }
    }

    static void lower() {
        Field f = depth;
        if (f == null) return;
        try {
            f.setInt(null, Math.max(0, f.getInt(null) - 1));
        } catch (ReflectiveOperationException | RuntimeException e) {
            depth = null;
        }
    }

    private static Field field() {
        if (looked) return depth;
        looked = true;
        try {
            Class<?> c = Class.forName("com.tacz.guns.client.renderer.item.DisplayItemRenderContext", false,
                    TaczStaticGuns.class.getClassLoader());
            Field f = c.getDeclaredField("depth");
            f.setAccessible(true);
            depth = f;
            CausticaMod.LOGGER.info("[Caustica RT] TaCZ found: guns are captured as plain models for the ray tracer");
        } catch (ClassNotFoundException e) {
            // TaCZ not installed
        } catch (ReflectiveOperationException | RuntimeException e) {
            CausticaMod.LOGGER.warn("[Caustica RT] TaCZ static gun switch unavailable", e);
        }
        return depth;
    }
}
