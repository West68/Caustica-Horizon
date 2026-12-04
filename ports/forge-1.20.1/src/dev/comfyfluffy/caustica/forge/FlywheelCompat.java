package dev.comfyfluffy.caustica.forge;

import dev.comfyfluffy.caustica.extvk.ExtVk;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Flywheel (Create and its add-ons) draws its moving parts with instanced OpenGL that the ray tracer never sees.
 * While the ray traced world is shown its backend is switched off, so those mods fall back to their block entity
 * renderers, which go through the game's buffers and are captured. Switched back when ray tracing stops. Checked
 * once per client tick (a field read), so Flywheel's own reloads are overridden again. Any failure disables it.
 */
final class FlywheelCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger("Caustica");
    private static boolean prepared;
    private static boolean broken;
    private static boolean forced;
    private static Field backend;
    private static Object off;
    private static Method choose;
    private static Method resetAll;

    private FlywheelCompat() {
    }

    static void tick() {
        if (broken || Minecraft.getInstance().level == null) {
            return;
        }
        try {
            if (!prepared && !prepare()) {
                return;
            }
            boolean want = ExtVkBridge.tracing();
            if (want) {
                if (backend.get(null) != off) {
                    backend.set(null, off);
                    resetAll.invoke(null);
                    if (!forced) {
                        LOGGER.info("[Caustica RT] Flywheel backend switched off while ray tracing; Create and similar mods draw through block entity renderers");
                    }
                    forced = true;
                }
            } else if (forced) {
                forced = false;
                choose.invoke(null);
                resetAll.invoke(null);
                LOGGER.info("[Caustica RT] Flywheel backend restored: {}", backend.get(null));
            }
        } catch (Throwable t) {
            broken = true;
            LOGGER.warn("[Caustica RT] Flywheel compatibility disabled", t);
        }
    }

    private static boolean prepare() throws ReflectiveOperationException {
        Class<?> manager;
        try {
            manager = Class.forName("dev.engine_room.flywheel.impl.BackendManagerImpl");
        } catch (ClassNotFoundException absent) {
            broken = true; // not installed: nothing to do, ever
            return false;
        }
        backend = manager.getDeclaredField("backend");
        backend.setAccessible(true);
        off = manager.getField("OFF_BACKEND").get(null);
        choose = manager.getDeclaredMethod("chooseBackend");
        choose.setAccessible(true);
        resetAll = Class.forName("dev.engine_room.flywheel.impl.visualization.VisualizationManagerImpl").getMethod("resetAll");
        prepared = true;
        LOGGER.info("[Caustica RT] Flywheel found; its backend follows ray tracing");
        return true;
    }
}
