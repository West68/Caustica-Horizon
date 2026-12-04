package dev.comfyfluffy.caustica.legacy;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;

/** Faces know their sprite in these versions. */
public final class SpriteFinder {
    public TextureAtlasSprite find(BlockQuad quad) {
        return quad.sprite;
    }
}
