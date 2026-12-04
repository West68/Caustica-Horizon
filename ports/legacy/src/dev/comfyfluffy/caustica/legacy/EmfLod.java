package dev.comfyfluffy.caustica.legacy;

import dev.comfyfluffy.caustica.CausticaMod;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Entity Model Features animates distant mobs only every few frames (animation LOD) and repeats the last pose in
 * between. Ray tracing reprojects with per-frame motion (DLSS RR, frame generation), so half-rate poses show as
 * twitching limbs. While the ray tracer captures entities the LOD distance is set to 0 (full rate); the player's
 * value is put back right after. Same idea as RtEmfReplayScope in 26.2; without EMF this does nothing.
 * Render thread only.
 */
public final class EmfLod {
    private static boolean prepared;
    private static boolean unavailable;
    private static Object handler;
    private static Method getConfig;
    private static Field distance;
    private static Method resetDecision;
    private static int saved = -1;

    private EmfLod() {
    }

    public static void suspend() {
        if (unavailable) {
            return;
        }
        try {
            if (!prepared) {
                Class<?> emf;
                try {
                    emf = Class.forName("traben.entity_model_features.EMF");
                } catch (ClassNotFoundException absent) {
                    unavailable = true;
                    return;
                }
                handler = emf.getMethod("config").invoke(null);
                getConfig = handler.getClass().getMethod("getConfig");
                distance = Class.forName("traben.entity_model_features.config.EMFConfig").getField("animationLODDistance");
                resetDecision = Class.forName("traben.entity_model_features.utils.EMFLODHandler").getMethod("setNullLodFrameSkipping");
                prepared = true;
                CausticaMod.LOGGER.info("[Caustica RT] EMF found: its animation LOD is suspended while entities are ray traced");
            }
            Object config = getConfig.invoke(handler);
            saved = distance.getInt(config);
            distance.setInt(config, 0);
            resetDecision.invoke(null);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            unavailable = true;
            saved = -1;
            CausticaMod.LOGGER.warn("[Caustica RT] EMF animation LOD cannot be suspended; distant mobs may twitch", e);
        }
    }

    public static void restore() {
        if (saved < 0) {
            return;
        }
        try {
            distance.setInt(getConfig.invoke(handler), saved);
            resetDecision.invoke(null);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            unavailable = true;
            CausticaMod.LOGGER.warn("[Caustica RT] EMF animation LOD could not be restored", e);
        } finally {
            saved = -1;
        }
    }
}
