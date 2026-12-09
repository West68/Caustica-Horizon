package dev.comfyfluffy.caustica.rt.material;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
//? if <26.4 {
import net.minecraft.world.level.block.SoundType;
//?} else {
/*import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.block.sounds.BlockSoundSet;
import net.minecraft.world.level.block.sounds.BlockSoundSets;
*///?}
import net.minecraft.world.level.block.state.BlockState;

import java.util.Set;

/**
 * Semantic profile classifier used only while resolving a compiled material ID. Physical values are
 * copied into immutable {@link RtMaterialDesc} records at resource load; terrain primitives carry IDs.
 */
public final class RtMaterials {
    private static final String[] ORE_SPRITES = {"coal_ore", "iron_ore", "copper_ore", "gold_ore", "redstone_ore",
            "emerald_ore", "lapis_ore", "diamond_ore", "nether_gold_ore", "nether_quartz_ore"};
    private RtMaterials() {}

    public enum Profile {
        // The first four are the sprite-classifiable profiles ({@link #profile} can only return these);
        // RtMaterialRegistry's variant index depends on their ordinals (checked at its class load).
        // WATER/LAVA exist only for the dedicated fluid singleton headers.
        DEFAULT(0.9f, 0.0f),
        METAL(0.3f, 1.0f),
        GLASS(0.1f, 0.0f),
        SMOOTH(0.35f, 0.0f),
        WATER(0.08f, 0.0f),
        LAVA(0.7f, 0.0f);

        private final float roughness;
        private final float metalness;

        Profile(float roughness, float metalness) {
            this.roughness = roughness;
            this.metalness = metalness;
        }

        public float roughness() {
            return roughness;
        }

        public float metalness() {
            return metalness;
        }
    }

    public static boolean refractiveSprite(String name,boolean translucent) {
        if(!translucent || name==null)return false;
        String p=name.toLowerCase(java.util.Locale.ROOT);
        return p.contains("glass") || p.contains("ice") || p.contains("slime") || p.contains("honey");
    }
    /**
     * Vanilla clear glass/panes render in the cutout layer, whose fully transparent pane centre is a hole
     * to the alpha test (and an OMM-transparent region), so it had no refraction at all. Route them through
     * the translucent dielectric like stained glass: alpha becomes slab tint, the centre stays clear.
     */
    public static boolean clearGlass(BlockState state) {
        //? if <26.4 {
        if(state==null || state.getSoundType()!=SoundType.GLASS)return false;
        //?} else {
        /*if(state==null || state.getSounds().orElse(null)!=BlockSoundSets.GLASS)return false;
        *///?}
        String path=net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        return path.endsWith("glass") || path.endsWith("glass_pane");
    }
    /** Item-side counterpart of {@link #clearGlass}: held/dropped items carry no BlockState. */
    public static boolean clearGlassSprite(String name) {
        if(name==null)return false;
        String p=name.toLowerCase(java.util.Locale.ROOT);
        return p.endsWith("glass") || p.endsWith("glass_pane_top");
    }
    /** Item atlases can report clear glass as solid/cutout; its sprite still identifies the dielectric. */
    public static boolean refractiveItemSprite(String name, boolean translucent) {
        // Only block textures are dielectric slabs; flat item sprites (spyglass, glass_bottle, slime_ball,
        // honeycomb, melon_slice …) merely contain the keyword and would become a full-quad glass sheet.
        if (name == null || !name.toLowerCase(java.util.Locale.ROOT).contains("block/")) return false;
        return refractiveSprite(name, translucent || clearGlassSprite(name));
    }
    /** Canonical ore sprites and pack-specific variants, without matching unrelated names such as spores. */
    public static boolean oreSprite(String name) {
        if (name == null) return false;
        String path = name.substring(name.lastIndexOf('/') + 1).toLowerCase(java.util.Locale.ROOT);
        if (path.endsWith(".png")) path = path.substring(0, path.length() - 4);
        if (path.startsWith("deepslate_")) path = path.substring(10);
        for (String ore : ORE_SPRITES)
            if (path.equals(ore) || path.startsWith(ore + "_")) return true;
        return false;
    }
    /** Optional colored emitters: 1 redstone block, 2 emerald block, 3 lapis block, 0 anything else. */
    public static int coloredLightKind(String name) {
        if (name == null || !name.startsWith("minecraft:") || !name.contains("block/")) return 0;
        String path = name.substring(name.lastIndexOf('/') + 1);
        if (path.endsWith(".png")) path = path.substring(0, path.length() - 4);
        return switch (path) {
            case "redstone_block" -> 1;
            case "emerald_block" -> 2;
            case "lapis_block" -> 3;
            default -> 0;
        };
    }
    public static boolean refractive(BlockState state,boolean translucent) {
        //? if <26.4 {
        boolean isGlass = state!=null && state.getSoundType()==SoundType.GLASS;
        //?} else {
        /*boolean isGlass = state!=null && state.getSounds().orElse(null)==BlockSoundSets.GLASS;
        *///?}
        return translucent && state!=null && (isGlass
            || state.is(Blocks.ICE) || state.is(Blocks.FROSTED_ICE)
            || state.is(Blocks.SLIME_BLOCK) || state.is(Blocks.HONEY_BLOCK));
    }

    /** Water roughness; near-smooth so DLSS-RR resolves stable reflections. */
    public static final float WATER_ROUGH = Profile.WATER.roughness();
    /** Lava: opaque emitter, moderately rough. */
    public static final float LAVA_ROUGH = Profile.LAVA.roughness();
    /** Default entity roughness. */
    public static final float ENTITY_ROUGH = 0.8f;

    private static final Set<Block> SMOOTH = Set.of(
            Blocks.QUARTZ_BLOCK, Blocks.SMOOTH_QUARTZ, Blocks.QUARTZ_BRICKS, Blocks.QUARTZ_PILLAR,
            Blocks.SMOOTH_STONE, Blocks.OBSIDIAN, Blocks.CRYING_OBSIDIAN,
            Blocks.POLISHED_GRANITE, Blocks.POLISHED_DIORITE, Blocks.POLISHED_ANDESITE,
            Blocks.POLISHED_DEEPSLATE, Blocks.POLISHED_BLACKSTONE,
            Blocks.PRISMARINE, Blocks.PRISMARINE_BRICKS, Blocks.DARK_PRISMARINE);

    /** Perceptual roughness for this block's surface. */
    public static float roughness(BlockState state) {
        return profile(state).roughness();
    }

    /** Stable, finite heuristic profile used as part of a compiled material key. */
    public static Profile profile(BlockState state) {
        if (state == null) return Profile.DEFAULT;
        //? if <26.4 {
        SoundType sound = state.getSoundType();
        if (isMetal(sound)) return Profile.METAL;
        if (sound == SoundType.GLASS) return Profile.GLASS;
        //?} else {
        /*ResourceKey<BlockSoundSet> sound = state.getSounds().orElse(null);
        if (isMetal(sound)) return Profile.METAL;
        if (sound == BlockSoundSets.GLASS) return Profile.GLASS;
        *///?}
        if (SMOOTH.contains(state.getBlock())) return Profile.SMOOTH;
        return Profile.DEFAULT;
    }

    /** Metalness (1 = conductor: F0 tinted by albedo, no diffuse; 0 = dielectric). */
    public static float metalness(BlockState state) {
        return profile(state).metalness();
    }

    //? if <26.4 {
    private static boolean isMetal(SoundType sound) {
        return sound == SoundType.METAL || sound == SoundType.COPPER
                || sound == SoundType.NETHERITE_BLOCK || sound == SoundType.ANVIL
                || sound == SoundType.CHAIN;
    }
    //?} else {
    /*private static boolean isMetal(ResourceKey<BlockSoundSet> sound) {
        return sound == BlockSoundSets.METAL || sound == BlockSoundSets.COPPER
                || sound == BlockSoundSets.NETHERITE_BLOCK || sound == BlockSoundSets.ANVIL
                || sound == BlockSoundSets.CHAIN;
    }
    *///?}
}
