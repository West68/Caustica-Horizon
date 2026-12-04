package dev.comfyfluffy.caustica.legacy;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;

/** {@code tint} is ARGB. */
public record FluidModel(TextureAtlasSprite still, TextureAtlasSprite flowing, int tint, ChunkSectionLayer layer) {
}
