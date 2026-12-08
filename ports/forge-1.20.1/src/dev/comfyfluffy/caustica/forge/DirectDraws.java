package dev.comfyfluffy.caustica.forge;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import dev.comfyfluffy.caustica.extvk.ExtVk;
import dev.comfyfluffy.caustica.legacy.VertexOutput;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Second compatibility layer: geometry that mods hand straight to OpenGL (Tesselator, their own buffer sources)
 * instead of through the buffers the game gives them. The vertices are read where they are uploaded
 * (BufferUploaderMixin) and become ray traced geometry:
 * <ul>
 * <li>while the ray tracer captures an entity or block entity, they go into that capture, in its space;</li>
 * <li>while other mods handle a world render stage, they are kept (view space) and replayed into the scene when
 * it is built (RtEntities, through SharedBuffers.replay).</li>
 * </ul>
 * The game's own batches are never taken here (they are captured elsewhere): draws flushed from the game's shared
 * buffer sources are skipped, and so are the sky and weather stages. Huge geometry (sky domes, beams) is dropped.
 * Draws that cannot be read (a mod's own vertex buffer objects) stay with the fallback layer and are logged once per
 * caller. Any error disables this until the game restarts. Render thread only.
 */
public final class DirectDraws {
    private static final Logger LOGGER = LoggerFactory.getLogger("Caustica");
    private static final ResourceLocation WHITE = new ResourceLocation("caustica", "rt_white");
    private static final int MAX_QUADS = 32768;
    private static final float MAX_DISTANCE = 384f;
    private static final int FLOATS = 9; // x y z u v nx ny nz colour

    public static volatile boolean enabled = true;
    private static boolean broken;
    private static boolean inStage;
    private static RenderLevelStageEvent.Stage stage;
    private static int vanillaFlush;
    private static MultiBufferSource.BufferSource mainSource;

    private static float[] data = new float[1024 * 4 * FLOATS];
    private static int quads;
    private static final List<Batch> batches = new ArrayList<>();
    private static int batchCount;

    private static final Matrix4f BASE_INVERSE = new Matrix4f();
    private static boolean baseIdentity = true;
    private static final Matrix4f M = new Matrix4f();
    private static final Matrix4f VIEW_INVERSE = new Matrix4f();
    private static final Vector4f P = new Vector4f();
    private static final Vector3f N = new Vector3f();

    private static final Map<Integer, ResourceLocation> TEXTURES = new HashMap<>();
    private static long texturesBuilt;
    private static Field byPath;
    private static final Set<String> LOGGED = new HashSet<>();
    private static final Set<String> SEEN = new HashSet<>();
    private static long draws, capturedQuads, droppedDraws, lastReport;

    private static final class Batch {
        RenderType type;
        boolean emissive;
        int first;
        int count;
    }

    private DirectDraws() {
    }

    // ---- Frame and stage bookkeeping (ExtVkBridge) ----

    static void frameStart() {
        quads = 0;
        batchCount = 0;
        inStage = false;
        vanillaFlush = 0;
        long now = System.nanoTime();
        if (now - lastReport > 10_000_000_000L) {
            if (draws > 0 || droppedDraws > 0) {
                LOGGER.info("[Caustica RT] direct draws in the last 10 s: {} captured ({} faces), {} dropped (too large or unreadable)",
                        draws, capturedQuads, droppedDraws);
            }
            draws = capturedQuads = droppedDraws = 0;
            lastReport = now;
        }
    }

    /** HIGHEST priority: what follows in this stage is drawn by other mods. */
    static void stageBegin(RenderLevelStageEvent.Stage s) {
        stage = s;
        inStage = s != RenderLevelStageEvent.Stage.AFTER_SKY && s != RenderLevelStageEvent.Stage.AFTER_WEATHER;
        if (mainSource == null && CaptureBuffers.active() == null) {
            mainSource = Minecraft.getInstance().renderBuffers().bufferSource();
        }
    }

    static void stageEnd() {
        inStage = false;
    }

    /**
     * True when the game's own immediate-mode batch for the stage being drawn is not needed: the traced picture
     * already contains that geometry and {@link GlFallback} only restores GL colour where GL is clearly nearer.
     * Off unless {@code gl-skip=} names the stage (see GlWorldSkip); the capture above has already read the
     * vertices, so the ray tracer keeps the geometry either way.
     */
    public static boolean skipCurrentStage() {
        return !broken && stage != null && ExtVkBridge.tracing() && skipsStage();
    }

    private static boolean skipsStage() {
        int i = ExtVkBridge.stageIndex(stage);
        return i >= 0 && i < GlWorldTimer.STAGES.length && GlWorldSkip.skips(GlWorldTimer.STAGES[i]);
    }

    /** The camera rotation of this frame, before the scene is built. */
    static void setView(Matrix4fc view) {
        view.invert(VIEW_INVERSE);
    }

    /** CaptureBuffers.begin: the capture's vertices are relative to the model-view matrix of this moment. */
    static void captureBegin() {
        Matrix4f mv = RenderSystem.getModelViewMatrix();
        baseIdentity = (mv.properties() & Matrix4fc.PROPERTY_IDENTITY) != 0;
        if (!baseIdentity) {
            mv.invert(BASE_INVERSE);
        }
    }

    /** BufferSource.endBatch of the game's shared source: the game's own batches, captured elsewhere. */
    public static void flushBegin(MultiBufferSource.BufferSource source) {
        if (source == mainSource) {
            vanillaFlush++;
        }
    }

    public static void flushEnd(MultiBufferSource.BufferSource source) {
        if (source == mainSource && vanillaFlush > 0) {
            vanillaFlush--;
        }
    }

    // ---- Interception (BufferUploaderMixin) ----

    public static void onDraw(BufferBuilder.RenderedBuffer buffer) {
        if (!enabled || broken || buffer == null || !ExtVkBridge.tracing() || !RenderSystem.isOnRenderThread()) {
            return;
        }
        MultiBufferSource target = CaptureBuffers.target();
        if (target == null && (!inStage || vanillaFlush > 0)) {
            return;
        }
        try {
            read(buffer, target);
        } catch (Throwable t) {
            broken = true;
            LOGGER.warn("[Caustica RT] capturing mods' direct draws failed and is off until restart", t);
        }
    }

    /**
     * Quad particles are traced (RtEntities). The game's own OpenGL copy of them was put back over the traced
     * picture by the fallback layer as hard vanilla-coloured squares (rain splashes), flickering under the
     * denoiser. While tracing, the game skips drawing them; the ray tracer's own capture still runs.
     */
    public static boolean skipGlParticle(Object consumer) {
        return !(consumer instanceof dev.comfyfluffy.caustica.rt.entity.RtParticleCapture) && ExtVkBridge.tracing();
    }

    /** A mod's own vertex buffer object: nothing to read back; the fallback layer shows it. */
    public static void onVertexBuffer() {
        if (!enabled || broken || !inStage || !ExtVkBridge.tracing()) {
            return;
        }
        note("own vertex buffer, not captured (fallback display shows it)", 0, null);
    }

    private static void read(BufferBuilder.RenderedBuffer buffer, MultiBufferSource target) {
        BufferBuilder.DrawState state = buffer.drawState();
        VertexFormat.Mode mode = state.mode();
        if (state.indexOnly() || state.vertexCount() < 3 || switch (mode) {
            case QUADS, TRIANGLES, TRIANGLE_STRIP, TRIANGLE_FAN -> false;
            default -> true;
        }) {
            return;
        }
        VertexFormat format = state.format();
        int stride = format.getVertexSize();
        int pos = -1, color = -1, uv = -1, normal = -1;
        boolean lightmap = false;
        int offset = 0;
        for (VertexFormatElement e : format.getElements()) {
            switch (e.getUsage()) {
                case POSITION -> pos = e.getType() == VertexFormatElement.Type.FLOAT && e.getCount() >= 3 ? offset : -2;
                case COLOR -> color = e.getType() == VertexFormatElement.Type.UBYTE && e.getCount() == 4 ? offset : -1;
                case UV -> {
                    if (e.getIndex() == 0 && e.getType() == VertexFormatElement.Type.FLOAT) {
                        uv = offset;
                    } else if (e.getIndex() == 2) {
                        lightmap = true;
                    }
                }
                case NORMAL -> normal = e.getType() == VertexFormatElement.Type.BYTE ? offset : -1;
                default -> {
                }
            }
            offset += e.getByteSize();
        }
        if (pos < 0) {
            droppedDraws++;
            return;
        }
        ResourceLocation texture = uv >= 0 ? texture(RenderSystem.getShaderTexture(0)) : null;
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        RenderType type = blend ? RenderType.entityTranslucent(texture == null ? WHITE : texture)
                : RenderType.entityCutoutNoCull(texture == null ? WHITE : texture);
        boolean emissive = !lightmap; // drawn without the light map: full bright in the game as well

        ByteBuffer v = buffer.vertexBuffer().duplicate().order(ByteOrder.nativeOrder());
        int[] corners = triangles(buffer, state);
        Matrix4f mv = RenderSystem.getModelViewMatrix();
        if (target != null) {
            if (baseIdentity) {
                M.set(mv);
            } else {
                BASE_INVERSE.mul(mv, M);
            }
        } else {
            M.set(mv);
        }
        // Size guard and transform, into the scratch area at the end of data.
        int faces = corners == null ? state.vertexCount() / 4 : corners.length / 3;
        if (faces == 0 || quads + faces > MAX_QUADS) {
            droppedDraws++;
            return;
        }
        ensure((quads + faces) * 4 * FLOATS);
        int start = quads * 4 * FLOATS;
        int w = start;
        for (int f = 0; f < faces; f++) {
            for (int c = 0; c < 4; c++) {
                int index = corners == null ? f * 4 + c : corners[f * 3 + Math.min(c, 2)];
                int at = index * stride;
                P.set(v.getFloat(at + pos), v.getFloat(at + pos + 4), v.getFloat(at + pos + 8), 1f);
                M.transform(P);
                if (!Float.isFinite(P.x) || !Float.isFinite(P.y) || !Float.isFinite(P.z)
                        || Math.abs(P.x) > MAX_DISTANCE || Math.abs(P.y) > MAX_DISTANCE || Math.abs(P.z) > MAX_DISTANCE) {
                    droppedDraws++;
                    return;
                }
                if (normal >= 0) {
                    N.set(v.get(at + normal) / 127f, v.get(at + normal + 1) / 127f, v.get(at + normal + 2) / 127f);
                    M.transformDirection(N);
                    if (N.lengthSquared() > 1e-8f) {
                        N.normalize();
                    }
                } else {
                    N.set(0f, 1f, 0f);
                }
                data[w] = P.x;
                data[w + 1] = P.y;
                data[w + 2] = P.z;
                data[w + 3] = uv >= 0 ? v.getFloat(at + uv) : 0f;
                data[w + 4] = uv >= 0 ? v.getFloat(at + uv + 4) : 0f;
                data[w + 5] = N.x;
                data[w + 6] = N.y;
                data[w + 7] = N.z;
                int rgba = color >= 0 ? v.getInt(at + color) : -1; // bytes r g b a, little endian
                data[w + 8] = Float.intBitsToFloat(rgba);
                w += FLOATS;
            }
        }
        draws++;
        capturedQuads += faces;
        note(target != null ? "captured inside an entity or block entity" : "captured at " + stage, faces, texture);
        if (target != null) {
            VertexOutput out = (VertexOutput) target.getBuffer(type);
            emit(out, start, faces);
            return; // the scratch area is reused
        }
        Batch batch;
        if (batchCount == batches.size()) {
            batches.add(new Batch());
        }
        batch = batches.get(batchCount++);
        batch.type = type;
        batch.emissive = emissive;
        batch.first = quads;
        batch.count = faces;
        quads += faces;
    }

    /**
     * Triangles a mod draws from its own vertex buffers, handed over by a compatibility hook (PhysicsModCompat) with
     * the model-view matrix the mod draws them with. v: x y z u v rgba(bits) per vertex, three per triangle; the
     * colour is tinted by r g b. Kept and replayed like the draws read above; normals come from the triangles.
     */
    public static void external(Matrix4fc pose, float[] v, int vertices, int textureId, float r, float g, float b) {
        if (!enabled || broken || !ExtVkBridge.tracing() || !RenderSystem.isOnRenderThread()) {
            return;
        }
        try {
            int faces = vertices / 3;
            if (faces == 0 || quads + faces > MAX_QUADS) {
                droppedDraws++;
                return;
            }
            ResourceLocation texture = texture(textureId);
            ensure((quads + faces) * 4 * FLOATS);
            int w = quads * 4 * FLOATS;
            for (int f = 0; f < faces; f++) {
                int base = w;
                for (int c = 0; c < 3; c++) {
                    int at = (f * 3 + c) * PhysicsModCompat.FLOATS;
                    P.set(v[at], v[at + 1], v[at + 2], 1f);
                    pose.transform(P);
                    if (!Float.isFinite(P.x) || !Float.isFinite(P.y) || !Float.isFinite(P.z)
                            || Math.abs(P.x) > MAX_DISTANCE || Math.abs(P.y) > MAX_DISTANCE || Math.abs(P.z) > MAX_DISTANCE) {
                        droppedDraws++;
                        return;
                    }
                    int rgba = Float.floatToRawIntBits(v[at + 5]);
                    int tinted = Math.round((rgba & 255) * r) | Math.round((rgba >>> 8 & 255) * g) << 8
                            | Math.round((rgba >>> 16 & 255) * b) << 16 | rgba & 0xff000000;
                    data[w] = P.x;
                    data[w + 1] = P.y;
                    data[w + 2] = P.z;
                    data[w + 3] = v[at + 3];
                    data[w + 4] = v[at + 4];
                    data[w + 8] = Float.intBitsToFloat(tinted);
                    w += FLOATS;
                }
                System.arraycopy(data, w - FLOATS, data, w, FLOATS); // fourth corner = third: a triangle as a quad
                w += FLOATS;
                float ax = data[base + FLOATS] - data[base], ay = data[base + FLOATS + 1] - data[base + 1], az = data[base + FLOATS + 2] - data[base + 2];
                float bx = data[base + 2 * FLOATS] - data[base], by = data[base + 2 * FLOATS + 1] - data[base + 1], bz = data[base + 2 * FLOATS + 2] - data[base + 2];
                N.set(ay * bz - az * by, az * bx - ax * bz, ax * by - ay * bx);
                if (N.lengthSquared() > 1e-12f) {
                    N.normalize();
                } else {
                    N.set(0f, 1f, 0f);
                }
                for (int c = 0; c < 4; c++) {
                    data[base + c * FLOATS + 5] = N.x;
                    data[base + c * FLOATS + 6] = N.y;
                    data[base + c * FLOATS + 7] = N.z;
                }
            }
            draws++;
            capturedQuads += faces;
            note("own vertex buffer, traced through a compatibility hook", faces, texture);
            if (batchCount == batches.size()) {
                batches.add(new Batch());
            }
            Batch batch = batches.get(batchCount++);
            batch.type = RenderType.entityCutoutNoCull(texture == null ? WHITE : texture);
            batch.emissive = false;
            batch.first = quads;
            batch.count = faces;
            quads += faces;
        } catch (Throwable t) {
            broken = true;
            LOGGER.warn("[Caustica RT] capturing mods' direct draws failed and is off until restart", t);
        }
    }

    /** Corner indices of triangles, or null when the vertices are plain quads in order. */
    private static int[] triangles(BufferBuilder.RenderedBuffer buffer, BufferBuilder.DrawState state) {
        int n = state.vertexCount();
        if (!state.sequentialIndex()) {
            ByteBuffer ib = buffer.indexBuffer().duplicate().order(ByteOrder.nativeOrder());
            int count = state.indexCount() / 3 * 3;
            int[] out = new int[count];
            boolean shorts = state.indexType() == VertexFormat.IndexType.SHORT;
            for (int i = 0; i < count; i++) {
                int index = shorts ? Short.toUnsignedInt(ib.getShort(i * 2)) : ib.getInt(i * 4);
                if (index >= n) {
                    return new int[0];
                }
                out[i] = index;
            }
            return out;
        }
        return switch (state.mode()) {
            case QUADS -> null;
            case TRIANGLES -> {
                int[] out = new int[n / 3 * 3];
                for (int i = 0; i < out.length; i++) {
                    out[i] = i;
                }
                yield out;
            }
            case TRIANGLE_STRIP -> {
                int[] out = new int[Math.max(0, n - 2) * 3];
                for (int i = 0; i + 2 < n; i++) {
                    out[i * 3] = i;
                    out[i * 3 + 1] = i + 1;
                    out[i * 3 + 2] = i + 2;
                }
                yield out;
            }
            default -> { // fan
                int[] out = new int[Math.max(0, n - 2) * 3];
                for (int i = 1; i + 1 < n; i++) {
                    out[(i - 1) * 3] = 0;
                    out[(i - 1) * 3 + 1] = i;
                    out[(i - 1) * 3 + 2] = i + 1;
                }
                yield out;
            }
        };
    }

    private static void emit(VertexOutput out, int start, int faces) {
        int r = start;
        for (int f = 0; f < faces * 4; f++) {
            int rgba = Float.floatToRawIntBits(data[r + 8]);
            out.addVertex(data[r], data[r + 1], data[r + 2])
                    .setColor(rgba & 255, rgba >>> 8 & 255, rgba >>> 16 & 255, rgba >>> 24)
                    .setUv(data[r + 3], data[r + 4])
                    .setNormal(data[r + 5], data[r + 6], data[r + 7]);
            r += FLOATS;
        }
    }

    private static void ensure(int floats) {
        if (floats > data.length) {
            float[] grown = new float[Math.max(floats, data.length * 2)];
            System.arraycopy(data, 0, grown, 0, quads * 4 * FLOATS);
            data = grown;
        }
    }

    // ---- Replay into the scene (RtEntities, through SharedBuffers) ----

    public static boolean pending() {
        return batchCount > 0;
    }

    /** Feeds the kept geometry, now camera-relative world space, into the collector; returns the face count. */
    public static int replay(MultiBufferSource collector, boolean emissive) {
        int faces = 0;
        for (int b = 0; b < batchCount; b++) {
            Batch batch = batches.get(b);
            if (batch.emissive != emissive) {
                continue;
            }
            VertexOutput out = (VertexOutput) collector.getBuffer(batch.type);
            int r = batch.first * 4 * FLOATS;
            for (int i = 0; i < batch.count * 4; i++) {
                P.set(data[r], data[r + 1], data[r + 2], 1f);
                VIEW_INVERSE.transform(P);
                N.set(data[r + 5], data[r + 6], data[r + 7]);
                VIEW_INVERSE.transformDirection(N);
                int rgba = Float.floatToRawIntBits(data[r + 8]);
                out.addVertex(P.x, P.y, P.z)
                        .setColor(rgba & 255, rgba >>> 8 & 255, rgba >>> 16 & 255, rgba >>> 24)
                        .setUv(data[r + 3], data[r + 4])
                        .setNormal(N.x, N.y, N.z);
                r += FLOATS;
            }
            faces += batch.count;
        }
        return faces;
    }

    // ---- Helpers ----

    private static ResourceLocation texture(int id) {
        if (id <= 0) {
            return null;
        }
        ResourceLocation known = TEXTURES.get(id);
        long now = System.nanoTime();
        if (known == null && now - texturesBuilt > 1_000_000_000L) {
            texturesBuilt = now;
            TEXTURES.clear();
            try {
                if (byPath == null) {
                    byPath = TextureManager.class.getDeclaredField("byPath");
                    byPath.setAccessible(true);
                }
                @SuppressWarnings("unchecked")
                Map<ResourceLocation, AbstractTexture> all = (Map<ResourceLocation, AbstractTexture>) byPath.get(Minecraft.getInstance().getTextureManager());
                for (var e : all.entrySet()) {
                    TEXTURES.put(e.getValue().getId(), e.getKey());
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                LOGGER.warn("[Caustica RT] cannot list textures; mods' direct draws are captured white", e);
                texturesBuilt = Long.MAX_VALUE / 2;
            }
            known = TEXTURES.get(id);
        }
        return known;
    }

    /** Layer 5: once per caller and kind, which mod drew what, and what became of it. */
    private static void note(String what, int faces, ResourceLocation texture) {
        // The stack is only walked the first time a kind of draw is seen; after that this is one set lookup.
        if (LOGGED.size() >= 300 || !SEEN.add(what + "|" + texture)) {
            return;
        }
        String caller = StackWalker.getInstance().walk(frames -> frames.map(StackWalker.StackFrame::getClassName)
                .filter(c -> !c.startsWith("net.minecraft.") && !c.startsWith("com.mojang.") && !c.startsWith("net.minecraftforge.")
                        && !c.startsWith("dev.comfyfluffy.") && !c.startsWith("java.") && !c.startsWith("jdk.")
                        && !c.startsWith("org.spongepowered.") && !c.startsWith("cpw.") && !c.startsWith("org.lwjgl."))
                .findFirst().orElse("the game"));
        if (LOGGED.add(caller + "|" + what + "|" + texture)) {
            LOGGER.info("[Caustica RT] direct draw by {}: {} ({} faces, texture {})", caller, what, faces, texture);
        }
    }
}
