package dev.comfyfluffy.caustica.forge;

import dev.comfyfluffy.caustica.extvk.ExtVkSettings;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.fml.loading.LoadingModList;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * The window and present mixins are only applied with present=vulkan (and the full renderer on), and never next
 * to Super Resolution, which takes over the same window calls. Everyone else gets the game's classes unchanged.
 */
public final class PresentMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("Caustica");
    // Must not touch game classes: they are not transformed yet.
    private Boolean wanted;

    private boolean wanted() {
        if (wanted == null) {
            boolean want;
            try {
                ExtVkSettings settings = ExtVkSettings.load(FMLPaths.GAMEDIR.get());
                want = settings.enabled && settings.mode == ExtVkSettings.Mode.CAUSTICA && settings.vulkanPresent;
                LoadingModList mods = LoadingModList.get();
                if (want && (mods == null || mods.getModFileById("super_resolution") != null)) {
                    LOGGER.warn("[Caustica] present=vulkan is ignored: Super Resolution is installed and presents the window itself");
                    want = false;
                }
            } catch (Throwable t) {
                LOGGER.warn("[Caustica] could not read the settings for Vulkan presenting; it stays off", t);
                want = false;
            }
            wanted = want;
            LOGGER.info("[Caustica] Vulkan presenting hooks: {}", want ? "on" : "off");
        }
        return wanted;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String simple = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        if (simple.equals("GlTerrainSkipMixin")) { // Embeddium's chunk drawing; without Embeddium nothing to skip
            return PresentMixinPlugin.class.getClassLoader()
                    .getResource("me/jellysquid/mods/sodium/client/render/SodiumWorldRenderer.class") != null;
        }
        return !(simple.startsWith("Present") || simple.equals("WindowAccessor")) || wanted();
    }

    /**
     * Runs before the game's main class, so before LWJGL's MemoryStack reads its size. The default 64 KB is too
     * small to create a Vulkan instance on a machine with two GPUs (LWJGL lists each GPU's extensions on it).
     */
    @Override
    public void onLoad(String mixinPackage) {
        try {
            if (ExtVkSettings.load(FMLPaths.GAMEDIR.get()).enabled
                    && Integer.getInteger("org.lwjgl.system.stackSize", 0) < 1024) {
                System.setProperty("org.lwjgl.system.stackSize", "1024");
                org.lwjgl.system.Configuration.STACK_SIZE.set(1024);
                LOGGER.info("[Caustica] LWJGL stack size set to 1024 KB for Vulkan start-up");
            }
        } catch (Throwable t) {
            LOGGER.warn("[Caustica] could not raise the LWJGL stack size", t);
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
