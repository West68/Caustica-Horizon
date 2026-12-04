package dev.comfyfluffy.caustica.neoforge;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;

@Mod(value = "caustica", dist = Dist.CLIENT)
public final class CausticaNeoForge {
    public CausticaNeoForge(IEventBus modBus) {
        ExtVkBridge.register(modBus);
    }
}
