package dev.comfyfluffy.caustica.legacy;

import com.mojang.blaze3d.vertex.VertexConsumer;

/**
 * The vertex interface of newer versions on top of this version's. The renderer implements the new methods, and
 * the game calls the old ones. As in newer versions, a vertex ends where the next one begins.
 */
public interface VertexOutput extends VertexConsumer {
    VertexOutput addVertex(float x, float y, float z);

    VertexOutput setColor(int r, int g, int b, int a);

    VertexOutput setUv(float u, float v);

    VertexOutput setUv1(int u, int v);

    VertexOutput setUv2(int u, int v);

    VertexOutput setNormal(float x, float y, float z);

    /** ARGB. */
    default VertexOutput setColor(int argb) {
        return setColor(argb >> 16 & 255, argb >> 8 & 255, argb & 255, argb >>> 24);
    }

    default VertexOutput setLight(int light) {
        return setUv2(light & 0xFFFF, light >> 16 & 0xFFFF);
    }

    default void addVertex(float x, float y, float z, int argb, float u, float v, int overlay, int light,
                           float nx, float ny, float nz) {
        addVertex(x, y, z).setColor(argb).setUv(u, v).setUv1(overlay & 0xFFFF, overlay >> 16 & 0xFFFF).setLight(light)
                .setNormal(nx, ny, nz);
    }

    // ---- Called by the game ----

    @Override
    default VertexConsumer vertex(double x, double y, double z) {
        return addVertex((float) x, (float) y, (float) z);
    }

    @Override
    default VertexConsumer color(int r, int g, int b, int a) {
        return setColor(r, g, b, a);
    }

    @Override
    default VertexConsumer uv(float u, float v) {
        return setUv(u, v);
    }

    @Override
    default VertexConsumer overlayCoords(int u, int v) {
        return setUv1(u, v);
    }

    @Override
    default VertexConsumer uv2(int u, int v) {
        return setLight(u & 0xFFFF | v << 16); // as one value, because implementations may look at that
    }

    @Override
    default VertexConsumer normal(float x, float y, float z) {
        return setNormal(x, y, z);
    }

    @Override
    default void endVertex() {
    }

    /** Only used for outlines, which are not captured. */
    @Override
    default void defaultColor(int r, int g, int b, int a) {
    }

    @Override
    default void unsetDefaultColor() {
    }
}
