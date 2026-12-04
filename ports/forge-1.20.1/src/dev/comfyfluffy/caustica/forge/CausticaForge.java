package dev.comfyfluffy.caustica.forge;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;

@Mod("caustica")
public final class CausticaForge {
    public CausticaForge() {
        if (FMLEnvironment.dist == Dist.CLIENT) {
            ExtVkBridge.register(FMLJavaModLoadingContext.get().getModEventBus());
            // The "Config" button in the mod list opens the same settings.
            net.minecraftforge.fml.ModLoadingContext.get().registerExtensionPoint(
                    net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory.class,
                    () -> new net.minecraftforge.client.ConfigScreenHandler.ConfigScreenFactory(
                            (mc, parent) -> new dev.comfyfluffy.caustica.client.LegacyOptionsScreen(parent)));
        }
    }
}
