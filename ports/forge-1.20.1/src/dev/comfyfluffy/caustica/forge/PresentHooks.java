package dev.comfyfluffy.caustica.forge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Window;
import dev.comfyfluffy.caustica.extvk.ExtVkSettings;
import dev.comfyfluffy.caustica.extvk.ExtVkWindow;
import dev.comfyfluffy.caustica.mixin.WindowAccessor;
import dev.comfyfluffy.caustica.rt.host.ExternalMfg;
import net.minecraft.client.Minecraft;
import net.minecraftforge.fml.loading.FMLLoader;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.fml.loading.LoadingModList;
import net.minecraftforge.fml.loading.moddiscovery.ModFileInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/** What the window and present mixins call; keeps game types out of the shared extvk package. */
public final class PresentHooks {
    private static final Logger LOGGER = LoggerFactory.getLogger("Caustica");

    private PresentHooks() {
    }

    public static void beforeWindow() {
        Path gameDir = FMLPaths.GAMEDIR.get();
        ExtVkSettings settings = ExtVkSettings.load(gameDir);
        // Whatever the multiplier now: it can be switched to 3x or 4x in the game without a restart.
        if (settings.enabled && settings.vulkanPresent) {
            ExternalMfg.load(gameDir, LOGGER::info); // before NGX loads; only throws when going on is unsafe
        }
        ExtVkWindow.beforeWindowCreated(gameDir, "Caustica " + version() + ", Minecraft " + FMLLoader.versionInfo().mcVersion()
                + ", Forge " + FMLLoader.versionInfo().forgeVersion() + ", Oculus=" + loaded("oculus")
                + ", Embeddium=" + loaded("embeddium") + ", Super Resolution=" + loaded("super_resolution"), LOGGER::info);
    }

    public static void makeContextCurrent(Window window, long handle) {
        ExtVkWindow.makeContextCurrent(handle, replacement -> ((WindowAccessor) (Object) window).caustica$setWindow(replacement));
    }

    /** True if the presenter took the frame (the game must not draw into the window). */
    public static boolean present(RenderTarget target) {
        if (!ExtVkWindow.active()) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || target != mc.getMainRenderTarget()) {
            return false;
        }
        return ExtVkWindow.present(target.frameBufferId, target.width, target.height);
    }

    /** Before the interface is drawn into the main target. */
    public static void beforeInterface() {
        if (!ExtVkWindow.active()) {
            return;
        }
        RenderTarget target = Minecraft.getInstance().getMainRenderTarget();
        ExtVkWindow.beforeInterface(target.frameBufferId, target.width, target.height);
    }

    static boolean loaded(String id) {
        LoadingModList mods = LoadingModList.get();
        return mods != null && mods.getModFileById(id) != null;
    }

    private static String version() {
        LoadingModList mods = LoadingModList.get();
        ModFileInfo file = mods == null ? null : mods.getModFileById("caustica");
        return file == null ? "unknown" : file.versionString();
    }
}
