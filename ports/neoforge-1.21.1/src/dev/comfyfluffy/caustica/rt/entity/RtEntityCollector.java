package dev.comfyfluffy.caustica.rt.entity;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.comfyfluffy.caustica.legacy.LegacyGame;
import dev.comfyfluffy.caustica.legacy.RenderTypeInfo;
import dev.comfyfluffy.caustica.rt.accel.RtAccel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;

import java.util.ArrayList;
import java.util.List;

/**
 * Passed to the game's renderers in place of its own buffers. Every render type collects its vertices on its own,
 * because renderers may write to several at once (an enchanted item and its glint, for example). Only complete
 * faces reach the capture. Render thread only.
 */
public final class RtEntityCollector implements MultiBufferSource {
    private static boolean capturing;

    private final List<Part> parts = new ArrayList<>();
    private int used;
    private RtEntityCapture capture;

    /** A renderer is drawing into a collector right now, not onto the screen. */
    public static boolean capturing() {
        return capturing;
    }

    void begin(RtEntityCapture target) {
        capture = target;
        used = 0;
        capturing = true;
        firstPrim = target.prim.size();
        glintKeys.clear();
        glintSlots.clear();
        glintScales.clear();
    }

    /** Completes the last faces. */
    void end() {
        try {
            for (int i = 0; i < used; i++) {
                parts.get(i).finish();
            }
            if (!glintKeys.isEmpty()) {
                applyGlint();
            }
        } finally {
            discard();
        }
    }

    // ---- Enchantment glint ----
    // The game draws glint as a second pass over the very same faces with its own render type. Those faces are not
    // geometry of their own: each glint triangle is matched by position to the base triangle it repeats, which then
    // carries the glint texture and its scrolling UVs (the shaders' existing model-foil path).

    private int firstPrim;
    private final it.unimi.dsi.fastutil.longs.LongArrayList glintKeys = new it.unimi.dsi.fastutil.longs.LongArrayList();
    private final it.unimi.dsi.fastutil.ints.IntArrayList glintSlots = new it.unimi.dsi.fastutil.ints.IntArrayList();
    private final it.unimi.dsi.fastutil.floats.FloatArrayList glintScales = new it.unimi.dsi.fastutil.floats.FloatArrayList();
    private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap baseByKey = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    private static long glintMatched;
    private static long glintMissed;
    private static long glintLogged;

    private static long pointKey(float px, float py, float pz) {
        long h = Math.round(px * 2048f) * 0x9E3779B97F4A7C15L;
        h ^= Math.round(py * 2048f) * 0xC2B2AE3D27D4EB4FL;
        h ^= Math.round(pz * 2048f) * 0x165667B19E3779F9L;
        return h ^ (h >>> 29);
    }

    /** Independent of corner order and of which corner a strip starts with. */
    private static long triangleKey(long a, long b, long c) {
        return (a + b + c) * 31L + (a ^ b ^ c);
    }

    private long baseTriangleKey(int triangle) {
        long key = 0;
        long[] k = new long[3];
        for (int corner = 0; corner < 3; corner++) {
            int vertex = capture.idx.getInt(triangle * 3 + corner);
            k[corner] = pointKey(capture.verts.getFloat(vertex * 3), capture.verts.getFloat(vertex * 3 + 1),
                    capture.verts.getFloat(vertex * 3 + 2));
        }
        key = triangleKey(k[0], k[1], k[2]);
        return key;
    }

    private void applyGlint() {
        baseByKey.clear();
        int firstTriangle = firstPrim / 12;
        int triangles = capture.prim.size() / 12;
        for (int t = firstTriangle; t < triangles; t++) {
            baseByKey.putIfAbsent(baseTriangleKey(t), t);
        }
        float strength = net.minecraft.client.Minecraft.getInstance().options.glintStrength().get().floatValue();
        double speed = net.minecraft.client.Minecraft.getInstance().options.glintSpeed().get();
        long phase = (long) (net.minecraft.Util.getMillis() * speed * 8.0);
        int matched = 0;
        for (int i = 0; i < glintKeys.size(); i++) {
            int t = baseByKey.getOrDefault(glintKeys.getLong(i), -1);
            if (t < 0) {
                continue;
            }
            // RenderStateShard.setupGlintTexturing, read live.
            org.joml.Matrix4f matrix = new org.joml.Matrix4f().translation(-(phase % 110000L) / 110000f, (phase % 30000L) / 30000f, 0f)
                    .rotateZ(0.17453292f).scale(glintScales.getFloat(i));
            capture.applyModelFoil(t * 12, t * 12 + 12, glintSlots.getInt(i), matrix, strength);
            matched++;
        }
        glintMatched += matched;
        glintMissed += glintKeys.size() - matched;
        long now = System.nanoTime();
        if (now - glintLogged > 60_000_000_000L) {
            glintLogged = now;
            dev.comfyfluffy.caustica.CausticaMod.LOGGER.info("[Caustica RT] enchantment glint: {} faces placed, {} without a matching face (last minute)",
                    glintMatched, glintMissed);
            glintMatched = 0;
            glintMissed = 0;
        }
    }

    /** Also the way out after a renderer has thrown. */
    void discard() {
        for (Part part : parts) {
            part.type = null;
            part.info = null;
        }
        used = 0;
        capture = null;
        capturing = false;
    }

    @Override
    public VertexConsumer getBuffer(RenderType type) {
        for (int i = 0; i < used; i++) {
            Part part = parts.get(i);
            if (part.type == type) {
                if (part.connected()) {
                    part.finish(); // the game starts a new strip as well
                    part.restart();
                }
                return part;
            }
        }
        if (used == parts.size()) {
            parts.add(new Part());
        }
        Part part = parts.get(used++);
        part.type = type;
        part.info = RenderTypeInfo.of(type);
        part.material = -1;
        part.restart();
        return part;
    }

    private final class Part implements VertexConsumer {
        private RenderType type;
        private RenderTypeInfo info;
        private int slot;
        private int material; // -1: not looked up yet

        private final float[] x = new float[4];
        private final float[] y = new float[4];
        private final float[] z = new float[4];
        private final float[] u = new float[4];
        private final float[] v = new float[4];
        private final float[] normal = new float[3];
        private final int[] color = new int[4];
        private int count;  // complete vertices of the current face
        private int vertex; // vertices of the current strip
        private boolean open;
        private float px, py, pz, pu, pv, nx, ny, nz;
        private int pc;

        private void restart() {
            count = 0;
            vertex = 0;
            open = false;
        }

        private boolean connected() {
            return info.mode() == VertexFormat.Mode.TRIANGLE_STRIP || info.mode() == VertexFormat.Mode.TRIANGLE_FAN;
        }

        private void finish() {
            complete();
            count = 0; // an incomplete face is dropped
        }

        @Override
        public VertexConsumer addVertex(float nextX, float nextY, float nextZ) {
            complete(); // the attributes of a vertex follow its position, so only now is the last one known
            open = true;
            px = nextX;
            py = nextY;
            pz = nextZ;
            pu = pv = nx = ny = nz = 0f;
            pc = -1;
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            pc = (a & 255) << 24 | (r & 255) << 16 | (g & 255) << 8 | b & 255;
            return this;
        }

        @Override
        public VertexConsumer setUv(float nextU, float nextV) {
            pu = nextU;
            pv = nextV;
            return this;
        }

        @Override
        public VertexConsumer setUv1(int a, int b) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int a, int b) {
            return this;
        }

        @Override
        public VertexConsumer setNormal(float a, float b, float c) {
            nx = a;
            ny = b;
            nz = c;
            return this;
        }

        /** Items and blocks: the face knows its sprite, which has its own material. */
        @Override
        public void putBulkData(PoseStack.Pose pose, BakedQuad quad, float[] brightness, float r, float g, float b, float a,
                                int[] light, int overlay, boolean readColor) {
            if (info == null || info.skip() && !info.glint()) {
                return;
            }
            complete();
            TextureAtlasSprite sprite = quad.getSprite();
            boolean blocks = sprite != null && TextureAtlas.LOCATION_BLOCKS.equals(sprite.atlasLocation())
                    && TextureAtlas.LOCATION_BLOCKS.equals(info.texture());
            int oldSlot = slot;
            int oldMaterial = material;
            boolean holes = this.holes;
            if (blocks) {
                slot = 0;
                material = RtEntityTextures.INSTANCE.spriteMaterial(sprite, info.blends());
                this.holes = !LegacyGame.opaque(sprite.contents());
            }
            try {
                // The directional brightness is light, not colour; ray tracing adds its own.
                VertexConsumer.super.putBulkData(pose, quad, FULL_BRIGHTNESS, r, g, b, a, light, overlay, readColor);
                complete();
            } finally {
                slot = oldSlot;
                material = oldMaterial;
                this.holes = holes;
            }
        }

        private boolean holes;

        private void complete() {
            if (!open) {
                return;
            }
            open = false;
            if (capture == null || info == null || info.skip() && !info.glint()) {
                return;
            }
            if (count == 0) {
                normal[0] = nx;
                normal[1] = ny;
                normal[2] = nz;
            }
            x[count] = px;
            y[count] = py;
            z[count] = pz;
            u[count] = pu;
            v[count] = pv;
            color[count] = pc;
            count++;
            vertex++;
            switch (info.mode()) {
                case QUADS -> {
                    if (count == 4) {
                        quad();
                        count = 0;
                    }
                }
                case TRIANGLES -> {
                    if (count == 3) {
                        triangle(0, 1, 2);
                        count = 0;
                    }
                }
                case TRIANGLE_STRIP -> {
                    if (count == 3) {
                        triangle(0, vertex % 2 == 1 ? 1 : 2, vertex % 2 == 1 ? 2 : 1); // every other one is turned around
                        move(1, 0);
                        move(2, 1);
                        count = 2;
                    }
                }
                case TRIANGLE_FAN -> {
                    if (count == 3) {
                        triangle(0, 1, 2);
                        move(2, 1);
                        count = 2;
                    }
                }
                default -> count = 0;
            }
        }

        private void move(int from, int to) {
            x[to] = x[from];
            y[to] = y[from];
            z[to] = z[from];
            u[to] = u[from];
            v[to] = v[from];
            color[to] = color[from];
        }

        private boolean finite(int corners) {
            for (int i = 0; i < corners; i++) {
                if (!Float.isFinite(x[i] + y[i] + z[i] + u[i] + v[i])) {
                    return false; // one such value would spoil the whole acceleration structure
                }
            }
            return true;
        }

        private void select() {
            if (material < 0) {
                slot = RtEntityTextures.INSTANCE.slotFor(info);
                material = RtEntityTextures.INSTANCE.materialFor(info);
            }
            capture.clearUvRemap();
            capture.currentOrder = 0;
            capture.currentTexSlot = slot;
            capture.currentMaterialId = material;
            capture.currentAlphaBucket = info.opaque() && !holes ? RtAccel.ENTITY_BUCKET_OPAQUE : RtAccel.ENTITY_BUCKET_ANY_HIT;
        }

        /** A glint face: remembered by position, never emitted (see applyGlint). */
        private void glintTriangle(int a, int b, int c) {
            if (material < 0) {
                slot = RtEntityTextures.INSTANCE.slotFor(info);
                material = 0;
            }
            glintKeys.add(triangleKey(pointKey(x[a], y[a], z[a]), pointKey(x[b], y[b], z[b]), pointKey(x[c], y[c], z[c])));
            glintSlots.add(slot);
            // Item glint scrolls at scale 8, entity and armour-on-entity glint at 0.16 (setupGlintTexturing).
            glintScales.add(info.name().contains("entity_glint") ? 0.16f : 8f);
        }

        private void quad() {
            if (info.glint()) {
                if (finite(4)) {
                    glintTriangle(0, 1, 2);
                    glintTriangle(0, 2, 3);
                }
                return;
            }
            if (finite(4) && (color[1] != color[0] || color[2] != color[0] || color[3] != color[0])) {
                // A colour gradient (the dragon's death rays: white middle, clear purple rim): a direct quad keeps
                // one colour, the first corner's, and drops the face when that corner is clear.
                triangle(0, 1, 2);
                triangle(0, 2, 3);
                return;
            }
            if (finite(4) && color[0] >>> 24 != 0) {
                select();
                capture.addDirectQuad(x, y, z, u, v, normal[0], normal[1], normal[2], color[0]);
            }
        }

        private void triangle(int a, int b, int c) {
            if (info.glint()) {
                if (finite(3)) {
                    glintTriangle(a, b, c);
                }
                return;
            }
            if (finite(3) && (color[a] >>> 24 | color[b] >>> 24 | color[c] >>> 24) != 0) {
                select();
                corner(a);
                corner(b);
                corner(c);
            }
        }

        private void corner(int i) {
            capture.addTriangleVertex(x[i], y[i], z[i], color[i], u[i], v[i], 0f, 0f, 0f); // normal from the shape
        }
    }

    private static final float[] FULL_BRIGHTNESS = {1f, 1f, 1f, 1f};
}
