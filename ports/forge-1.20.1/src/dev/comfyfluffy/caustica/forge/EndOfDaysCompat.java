package dev.comfyfluffy.caustica.forge;

import dev.comfyfluffy.caustica.rt.RtComposite;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * End of Days (Zombie Invasion 100 Days): on a blood moon night it swaps the Overworld's moon for a red one by drawing
 * its own sky, which the ray traced sky replaces. Its blood-moon flag (GameOveral.OveralData.isIsBlood(), synced
 * from the server) is passed on each frame, and the ray tracer reddens its moon, halo and moonlight
 * (RtComposite.bloodMoon). Without the mod this finds nothing once and stays off.
 */
final class EndOfDaysCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger("Caustica");
    private static boolean looked, broken;
    private static Field data;
    private static Method isBlood;

    private EndOfDaysCompat() {
    }

    /** Render thread, once per frame. */
    static void frame() {
        if (broken) {
            return;
        }
        try {
            if (!looked) {
                looked = true;
                try {
                    Class<?> c = Class.forName("com.endofdays.mod.overal.GameOveral", false, EndOfDaysCompat.class.getClassLoader());
                    data = c.getField("OveralData");
                    isBlood = c.getMethod("isIsBlood");
                    LOGGER.info("[Caustica RT] End of Days found: its blood moon reddens the traced moon");
                } catch (ClassNotFoundException absent) {
                    broken = true;
                    return;
                }
            }
            Minecraft mc = Minecraft.getInstance();
            Object state = data.get(null);
            boolean blood = state != null && mc.level != null && mc.level.dimension() == Level.OVERWORLD
                    && Boolean.TRUE.equals(isBlood.invoke(state));
            RtComposite.bloodMoon = blood ? 1f : 0f;
        } catch (Throwable t) {
            broken = true;
            RtComposite.bloodMoon = 0f;
            LOGGER.warn("[Caustica RT] End of Days blood moon cannot be read; the traced moon stays white", t);
        }
    }
}
