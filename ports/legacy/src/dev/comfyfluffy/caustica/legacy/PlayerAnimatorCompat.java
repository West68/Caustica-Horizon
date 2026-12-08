package dev.comfyfluffy.caustica.legacy;

import java.lang.reflect.Method;

/**
 * Reflection-only bridge to player-animation-lib (playerAnimator, used by Better Combat) so first-person
 * third-person-model attack animations still render into the ray tracer without any hard dependency.
 */
public final class PlayerAnimatorCompat {
    private static boolean resolved;
    private static boolean available;
    private static Class<?> animatedPlayerClass;
    private static Method getAnimation;
    private static Method getFirstPersonMode;
    private static Object thirdPersonModelEnum;
    private static Method isFirstPersonPassMethod;
    private static Method setFirstPersonPassMethod;

    private PlayerAnimatorCompat() {
    }

    private static void ensureResolved() {
        if (resolved) {
            return;
        }
        resolved = true;
        try {
            Class<?> animPlayer = Class.forName("dev.kosmx.playerAnim.impl.IAnimatedPlayer");
            Class<?> applier = Class.forName("dev.kosmx.playerAnim.impl.animation.AnimationApplier");
            Class<?> fpMode = Class.forName("dev.kosmx.playerAnim.api.firstPerson.FirstPersonMode");
            animatedPlayerClass = animPlayer;
            getAnimation = animPlayer.getMethod("playerAnimator_getAnimation");
            getFirstPersonMode = applier.getMethod("getFirstPersonMode");
            thirdPersonModelEnum = fpMode.getField("THIRD_PERSON_MODEL").get(null);
            isFirstPersonPassMethod = fpMode.getMethod("isFirstPersonPass");
            setFirstPersonPassMethod = fpMode.getMethod("setFirstPersonPass", boolean.class);
            available = thirdPersonModelEnum != null;
        } catch (Throwable ignored) {
            available = false;
        }
    }

    /** True when playerAnimator is installed and currently replacing vanilla hands with THIRD_PERSON_MODEL. */
    public static boolean isFirstPersonModelActive(Object entity) {
        ensureResolved();
        if (!available || entity == null || !animatedPlayerClass.isInstance(entity)) {
            return false;
        }
        try {
            Object applier = getAnimation.invoke(entity);
            if (applier == null) {
                return false;
            }
            return getFirstPersonMode.invoke(applier) == thirdPersonModelEnum;
        } catch (Throwable ignored) {
            available = false;
            return false;
        }
    }

    /** Sets FirstPersonMode.firstPersonPass and returns the previous value (no-op returning false if absent). */
    public static boolean setFirstPersonPass(boolean value) {
        ensureResolved();
        if (!available) {
            return false;
        }
        try {
            boolean prev = (Boolean) isFirstPersonPassMethod.invoke(null);
            if (prev != value) {
                setFirstPersonPassMethod.invoke(null, value);
            }
            return prev;
        } catch (Throwable ignored) {
            available = false;
            return false;
        }
    }
}
