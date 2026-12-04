package dev.comfyfluffy.caustica.client;

import net.minecraft.world.level.block.state.BlockState;

/** Fancy World Animations is not supported here. */
public final class FancyWorldAnimationsCompat {
    private FancyWorldAnimationsCompat() {
    }

    public static boolean active() {
        return false;
    }

    public static boolean hides(BlockState state, int x, int y, int z) {
        return false;
    }

    public static void onSectionPublished(int x, int y, int z) {
    }
}
