package dev.comfyfluffy.caustica.legacy;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;

/** One face of a block model, decoded from the game's packed vertices. Reused for every face of a worker. */
public final class BlockQuad {
    private static final int STRIDE = 8; // position 3, colour, texture 2, light, normal

    private int[] data;
    private int tintIndex;
    private ChunkSectionLayer layer;
    TextureAtlasSprite sprite;

    /** Returns false for faces with another vertex layout, which some mods use. */
    boolean set(int[] vertices, int tintIndex, TextureAtlasSprite sprite, ChunkSectionLayer layer) {
        if (vertices.length != 4 * STRIDE) {
            return false;
        }
        data = vertices;
        this.tintIndex = tintIndex;
        this.sprite = sprite;
        this.layer = layer;
        return true;
    }

    private float value(int vertex, int element) {
        return Float.intBitsToFloat(data[vertex * STRIDE + element]);
    }

    public float x(int vertex) {
        return value(vertex, 0);
    }

    public float y(int vertex) {
        return value(vertex, 1);
    }

    public float z(int vertex) {
        return value(vertex, 2);
    }

    /** ARGB; stored as ABGR. */
    public int color(int vertex) {
        return ARGB.fromAbgr(data[vertex * STRIDE + 3]);
    }

    public float u(int vertex) {
        return value(vertex, 4);
    }

    public float v(int vertex) {
        return value(vertex, 5);
    }

    public int tintIndex() {
        return tintIndex;
    }

    public ChunkSectionLayer chunkLayer() {
        return layer;
    }

    /** Full block light baked into every vertex. */
    public boolean emissive() {
        for (int vertex = 0; vertex < 4; vertex++) {
            if ((data[vertex * STRIDE + 6] & 0xFFFF) < 15 << 4) {
                return false;
            }
        }
        return true;
    }
}
