package dev.comfyfluffy.caustica.forge;

import com.mojang.blaze3d.pipeline.RenderTarget;
import dev.comfyfluffy.caustica.rt.host.RtHosts;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps what only the game drew. The ray traced picture replaces the game's whole world picture, so anything a mod
 * draws with its own OpenGL calls (not through the buffers the ray tracer captures) used to vanish. Where the
 * game's opaque depth (taken before translucent blocks, so water and glass never count) is clearly nearer than the
 * traced depth, the game's own colour is put back. Thin slivers (waving plants, edge jitter) are removed by an
 * opening (5x5 erode, then dilate), so only solid objects survive.
 *
 * Monitored: the share of pixels taken from the game is measured with an occlusion query and logged every 10 s;
 * if it stays above half the screen, something is systematically wrong and the layer switches itself off.
 * Any OpenGL error or exception switches it off for the session. All OpenGL state it touches is restored.
 */
final class GlFallback {
    private static final Logger LOGGER = LoggerFactory.getLogger("Caustica");
    static volatile boolean enabled = true;

    private static final String VERTEX = "#version 150\n"
            + "void main(){vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2);gl_Position=vec4(p*2.0-1.0,0.0,1.0);}\n";
    private static final String COPY_DEPTH = "#version 150\nuniform sampler2D src;out vec4 o;\n"
            + "void main(){o=vec4(texelFetch(src,ivec2(gl_FragCoord.xy),0).r);}\n";
    private static final String MASK = "#version 150\n"
            + "uniform sampler2D glDepth;uniform sampler2D rtDepth;uniform sampler2D terrainDepth;uniform vec2 proj;"
            + "uniform float maxDist;uniform int useTerrain;out vec4 o;\n"
            + "float dist(float ndc){return proj.y/(ndc+proj.x);}\n"
            + "void main(){ivec2 p=ivec2(gl_FragCoord.xy);o=vec4(0.0);\n"
            + " float dw=texelFetch(glDepth,p,0).r;if(dw>=1.0)return;\n"
            // Only what was drawn after the terrain: chunk geometry is traced (and waves there, the game's does not).
            + " if(useTerrain!=0&&dw>=texelFetch(terrainDepth,p,0).r)return;\n"
            + " float zg=dist(dw*2.0-1.0);if(zg<=0.0||zg>maxDist)return;\n"
            + " ivec2 gs=textureSize(glDepth,0),rs=textureSize(rtDepth,0);\n"
            + " ivec2 q=ivec2((vec2(p)+0.5)*vec2(rs)/vec2(gs));float near=0.0;\n"
            + " for(int y=-1;y<=1;y++)for(int x=-1;x<=1;x++)near=max(near,texelFetch(rtDepth,clamp(q+ivec2(x,y),ivec2(0),rs-1),0).a);\n"
            + " float zr=near<=0.0?1e9:dist(1.0-2.0*near);\n"
            + " if(zg<zr*0.97-0.15)o=vec4(1.0);}\n";
    private static final String ERODE = "#version 150\nuniform sampler2D mask;out vec4 o;\n"
            + "void main(){ivec2 p=ivec2(gl_FragCoord.xy);ivec2 s=textureSize(mask,0);float m=1.0;\n"
            + " for(int y=-2;y<=2;y++)for(int x=-2;x<=2;x++)m=min(m,texelFetch(mask,clamp(p+ivec2(x,y),ivec2(0),s-1),0).r);\n"
            + " o=vec4(m);}\n";
    private static final String FINAL = "#version 150\nuniform sampler2D mask;uniform sampler2D eroded;uniform sampler2D glColor;out vec4 o;\n"
            + "void main(){ivec2 p=ivec2(gl_FragCoord.xy);if(texelFetch(mask,p,0).r<0.5)discard;\n"
            + " ivec2 s=textureSize(eroded,0);float m=0.0;\n"
            + " for(int y=-2;y<=2;y++)for(int x=-2;x<=2;x++)m=max(m,texelFetch(eroded,clamp(p+ivec2(x,y),ivec2(0),s-1),0).r);\n"
            + " if(m<0.5)discard;o=texelFetch(glColor,p,0);}\n";

    /** Traced surfaces clearly nearer than the game's depth (the first-person hand and gun, things only the ray
     *  tracer draws) are written into the game's depth, pushed back a little so the world's own surfaces never
     *  change; the block outline and name tags drawn afterwards then hide behind them. */
    private static final String TRACED_DEPTH = "#version 150\nuniform sampler2D rtDepth;uniform vec2 proj;uniform vec2 size;\n"
            + "void main(){ivec2 p=ivec2(gl_FragCoord.xy);ivec2 rs=textureSize(rtDepth,0);\n"
            + " ivec2 q=clamp(ivec2((vec2(p)+0.5)*vec2(rs)/size),ivec2(0),rs-1);\n"
            + " float r=texelFetch(rtDepth,q,0).a;if(r<=0.0||r>=1.0)discard;\n"
            + " float z=proj.y/((1.0-2.0*r)+proj.x);if(z<=0.0)discard;\n"
            + " z=z*1.03+0.15;gl_FragDepth=clamp((proj.y/z-proj.x)*0.5+0.5,0.0,1.0);}\n";

    private static boolean failed;
    private static boolean ready;
    private static int tracedProgram, tracedProj, tracedSize;
    private static boolean tracedFailed;
    private static boolean depthTaken;
    private static boolean terrainTaken;
    private static boolean terrainMissingLogged;
    private static int vao;
    private static int copyProgram, maskProgram, erodeProgram, finalProgram;
    private static int maskProj, maskMaxDist, maskUseTerrain;
    private static int depthTex, colorTex, maskTex, erodeTex, terrainTex;
    private static int depthFbo, colorFbo, maskFbo, erodeFbo, outFbo, terrainFbo;
    private static int width, height;
    private static final int[] QUERIES = new int[4];
    private static final boolean[] QUERY_PENDING = new boolean[4];
    private static final long[] QUERY_AREA = new long[4];
    private static int queryNext;
    private static long frames;
    private static double sumShare;
    private static double maxShare;
    private static int shareSamples;
    private static int highStreak;
    private static long lastLog = System.nanoTime();

    private GlFallback() {
    }

    private static boolean active() {
        return enabled && !failed;
    }

    static void frameStart() {
        depthTaken = false;
        terrainTaken = false;
    }

    /**
     * AFTER_CUTOUT_BLOCKS, before any other listener: the depth of the terrain alone. Terrain is traced, so only
     * what lies in front of it later (entities, block entities, mods' own drawing) can be missing from the picture.
     */
    static void snapshotTerrain(RenderTarget main) {
        if (!active() || GlTerrain.skip()) {
            return; // without the game's terrain the depth here is empty: nothing to tell apart
        }
        GlState state = GlState.save();
        try {
            if (!ensure(main)) {
                return;
            }
            pass(terrainFbo, copyProgram, main.getDepthTextureId(), 0, 0);
            terrainTaken = true;
        } catch (Throwable t) {
            fail("taking the terrain's depth", t);
        } finally {
            state.restore();
        }
    }

    /** AFTER_BLOCK_ENTITIES: the opaque world is complete, translucent blocks are not drawn yet. */
    static void snapshotDepth(RenderTarget main) {
        if (!active()) {
            return;
        }
        GlState state = GlState.save();
        try {
            if (!ensure(main)) {
                return;
            }
            pass(depthFbo, copyProgram, main.getDepthTextureId(), 0, 0);
            depthTaken = true;
        } catch (Throwable t) {
            fail("taking the game's depth", t);
        } finally {
            state.restore();
        }
    }

    /** AFTER_LEVEL, before the traced picture replaces the game's: keep the game's colour. */
    static void snapshotColor(RenderTarget main) {
        if (!active()) {
            return;
        }
        RtHosts.askForDepth(); // the traced depth of this frame, shared with OpenGL
        if (!depthTaken) {
            return;
        }
        int oldRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int oldDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        try {
            if (scissor) {
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
            }
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, main.frameBufferId);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, colorFbo);
            GL30.glBlitFramebuffer(0, 0, width, height, 0, 0, width, height, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        } catch (Throwable t) {
            fail("keeping the game's colour", t);
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, oldRead);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, oldDraw);
            if (scissor) {
                GL11.glEnable(GL11.GL_SCISSOR_TEST);
            }
        }
    }

    /** After the traced picture is in the game's colour texture: put back what only the game drew. */
    static void composite(RenderTarget main, Matrix4fc projection) {
        if (!active() || !depthTaken || main.width != width || main.height != height) {
            return;
        }
        int[] rt = RtHosts.sharedDepth();
        if (rt == null) {
            return;
        }
        GlState state = GlState.save();
        try {
            GL20.glUseProgram(maskProgram);
            GL20.glUniform2f(maskProj, projection.m22(), projection.m32());
            GL20.glUniform1f(maskMaxDist, 96.0f);
            GL20.glUniform1i(maskUseTerrain, terrainTaken ? 1 : 0);
            if (!terrainTaken && !terrainMissingLogged && !GlTerrain.skip()) {
                terrainMissingLogged = true;
                LOGGER.warn("[Caustica] GL fallback: no terrain depth this frame (stage AFTER_CUTOUT_BLOCKS did not "
                        + "fire); waving plants may show the game's still ones");
            }
            pass(maskFbo, maskProgram, depthTex, rt[0], terrainTex);
            pass(erodeFbo, erodeProgram, maskTex, 0, 0);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, outFbo);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D,
                    main.getColorTextureId(), 0);
            int q = queryNext;
            if (!QUERY_PENDING[q]) {
                GL15.glBeginQuery(GL15.GL_SAMPLES_PASSED, QUERIES[q]);
            }
            pass(outFbo, finalProgram, maskTex, erodeTex, colorTex);
            if (!QUERY_PENDING[q]) {
                GL15.glEndQuery(GL15.GL_SAMPLES_PASSED);
                QUERY_PENDING[q] = true;
                QUERY_AREA[q] = (long) width * height;
                queryNext = (q + 1) % QUERIES.length;
            }
            readQueries();
            if (frames++ < 5 || frames % 600 == 0) {
                int error = GL11.glGetError();
                if (error != GL11.GL_NO_ERROR) {
                    throw new IllegalStateException("OpenGL error 0x" + Integer.toHexString(error));
                }
            }
        } catch (Throwable t) {
            fail("putting back what only the game drew", t);
        } finally {
            state.restore();
        }
    }

    /** After the traced picture, before the outline and name tags; {@code main} is bound for drawing. */
    private static final String BOX_VERTEX = "#version 150\nuniform mat4 mvp;uniform vec3 lo;uniform vec3 hi;\n"
            + "const int idx[36]=int[36](0,1,3,0,3,2,4,6,7,4,7,5,0,4,5,0,5,1,2,3,7,2,7,6,0,2,6,0,6,4,1,5,7,1,7,3);\n"
            + "void main(){int c=idx[gl_VertexID];vec3 t=vec3(float(c&1),float((c>>1)&1),float((c>>2)&1));"
            + "gl_Position=mvp*vec4(mix(lo,hi,t),1.0);}\n";
    private static final String BOX_FRAGMENT = "#version 150\nout vec4 o;void main(){o=vec4(0.0);}\n";
    private static int boxProgram, boxMvp, boxLo, boxHi;
    private static boolean boxFailed;

    /**
     * The aimed-at block's own faces into the depth buffer, a little behind, so its outline hides behind the block
     * itself as in the game. The traced depth alone does not do this: it lies behind the displaced (bumpy) surface
     * and is pushed back on purpose, which let the top of the block's hidden edges show.
     */
    static void outlineBlockDepth(RenderTarget main, Matrix4fc projection, Matrix4fc view, net.minecraft.world.phys.Vec3 camera) {
        if (boxFailed || main.width <= 0 || main.height <= 0) {
            return;
        }
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.level == null || mc.getCameraEntity() == null
                || !(mc.hitResult instanceof net.minecraft.world.phys.BlockHitResult hit)
                || hit.getType() != net.minecraft.world.phys.HitResult.Type.BLOCK) {
            return;
        }
        net.minecraft.core.BlockPos pos = hit.getBlockPos();
        net.minecraft.world.level.block.state.BlockState block = mc.level.getBlockState(pos);
        if (block.isAir()) {
            return;
        }
        // the block itself (its outline shape), and the solid blocks around it, which hide the outline's edges
        // that run along them (their occlusion shape; plants and other see-through blocks hide nothing)
        java.util.List<net.minecraft.world.phys.AABB> boxes = new java.util.ArrayList<>(block.getShape(mc.level, pos,
                net.minecraft.world.phys.shapes.CollisionContext.of(mc.getCameraEntity())).toAabbs());
        if (boxes.isEmpty()) {
            return;
        }
        net.minecraft.core.BlockPos.MutableBlockPos near = new net.minecraft.core.BlockPos.MutableBlockPos();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    near.set(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
                    net.minecraft.world.level.block.state.BlockState other = mc.level.getBlockState(near);
                    if (!other.canOcclude()) {
                        continue;
                    }
                    for (net.minecraft.world.phys.AABB box : other.getOcclusionShape(mc.level, near).toAabbs()) {
                        boxes.add(box.move(dx, dy, dz));
                    }
                }
            }
        }
        GlState state = GlState.save();
        int depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        boolean offset = GL11.glIsEnabled(GL11.GL_POLYGON_OFFSET_FILL);
        float factor = GL11.glGetFloat(GL11.GL_POLYGON_OFFSET_FACTOR);
        float units = GL11.glGetFloat(GL11.GL_POLYGON_OFFSET_UNITS);
        try {
            if (boxProgram == 0) {
                if (vao == 0) {
                    vao = GL30.glGenVertexArrays();
                }
                boxProgram = programWith(BOX_VERTEX, BOX_FRAGMENT);
                boxMvp = GL20.glGetUniformLocation(boxProgram, "mvp");
                boxLo = GL20.glGetUniformLocation(boxProgram, "lo");
                boxHi = GL20.glGetUniformLocation(boxProgram, "hi");
            }
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, main.frameBufferId);
            GL11.glViewport(0, 0, main.width, main.height);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LESS); // only ever nearer
            GL11.glDepthMask(true);
            GL11.glColorMask(false, false, false, false);
            GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
            GL11.glPolygonOffset(1.0f, 2.0f); // a little behind, so the outline on its edges stays visible
            GL20.glUseProgram(boxProgram);
            org.joml.Matrix4f mvp = new org.joml.Matrix4f(projection).mul(view)
                    .translate((float) (pos.getX() - camera.x), (float) (pos.getY() - camera.y), (float) (pos.getZ() - camera.z));
            try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
                GL20.glUniformMatrix4fv(boxMvp, false, mvp.get(stack.mallocFloat(16)));
            }
            GL30.glBindVertexArray(vao);
            for (net.minecraft.world.phys.AABB box : boxes) {
                GL20.glUniform3f(boxLo, (float) box.minX, (float) box.minY, (float) box.minZ);
                GL20.glUniform3f(boxHi, (float) box.maxX, (float) box.maxY, (float) box.maxZ);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 36);
            }
        } catch (Throwable t) {
            boxFailed = true;
            LOGGER.error("[Caustica] writing the aimed-at block's depth for its outline failed; the outline draws as before", t);
        } finally {
            GL11.glPolygonOffset(factor, units);
            if (!offset) {
                GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
            }
            GL11.glDepthFunc(depthFunc);
            state.restore();
        }
    }

    static void tracedDepth(RenderTarget main, Matrix4fc projection) {
        if (tracedFailed || main.width <= 0 || main.height <= 0) {
            return;
        }
        int[] rt = RtHosts.sharedDepth();
        if (rt == null) {
            return;
        }
        GlState state = GlState.save();
        int depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        try {
            if (tracedProgram == 0) {
                if (vao == 0) {
                    vao = GL30.glGenVertexArrays();
                }
                tracedProgram = program(TRACED_DEPTH, "rtDepth");
                tracedProj = GL20.glGetUniformLocation(tracedProgram, "proj");
                tracedSize = GL20.glGetUniformLocation(tracedProgram, "size");
            }
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, main.frameBufferId);
            GL11.glViewport(0, 0, main.width, main.height);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_LESS); // only ever nearer
            GL11.glDepthMask(true);
            GL11.glColorMask(false, false, false, false);
            GL20.glUseProgram(tracedProgram);
            GL20.glUniform2f(tracedProj, projection.m22(), projection.m32());
            GL20.glUniform2f(tracedSize, main.width, main.height);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, rt[0]);
            GL30.glBindVertexArray(vao);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        } catch (Throwable t) {
            tracedFailed = true;
            LOGGER.error("[Caustica] writing the traced depth for the block outline failed; it draws as before", t);
        } finally {
            GL11.glDepthFunc(depthFunc);
            state.restore();
        }
    }

    private static void readQueries() {
        for (int i = 0; i < QUERIES.length; i++) {
            if (!QUERY_PENDING[i] || GL15.glGetQueryObjecti(QUERIES[i], GL15.GL_QUERY_RESULT_AVAILABLE) == 0) {
                continue;
            }
            long samples = GL15.glGetQueryObjecti(QUERIES[i], GL15.GL_QUERY_RESULT) & 0xFFFFFFFFL;
            QUERY_PENDING[i] = false;
            double share = QUERY_AREA[i] == 0 ? 0 : (double) samples / QUERY_AREA[i];
            sumShare += share;
            maxShare = Math.max(maxShare, share);
            shareSamples++;
            highStreak = share > 0.5 ? highStreak + 1 : 0;
            if (highStreak >= 90) {
                failed = true;
                LOGGER.warn("[Caustica] GL fallback switched itself off: {}% of the picture came from the game for 90 "
                        + "frames in a row, which means the depths do not agree (not a mod drawing on its own)",
                        Math.round(share * 100));
            }
        }
        long now = System.nanoTime();
        if (now - lastLog > 10_000_000_000L && shareSamples > 0) {
            LOGGER.info("[Caustica] GL fallback: {}% of the picture from the game on average, {}% at most (10 s)",
                    String.format("%.2f", 100 * sumShare / shareSamples), String.format("%.2f", 100 * maxShare));
            lastLog = now;
            sumShare = 0;
            maxShare = 0;
            shareSamples = 0;
        }
    }

    /** One full-screen triangle into {@code fbo}; textures on units 0, 1, 2 (0 = none). */
    private static void pass(int fbo, int program, int tex0, int tex1, int tex2) {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        GL11.glViewport(0, 0, width, height);
        GL20.glUseProgram(program);
        int[] textures = {tex0, tex1, tex2};
        for (int unit = 0; unit < 3; unit++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, textures[unit]);
        }
        GL30.glBindVertexArray(vao);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
    }

    private static boolean ensure(RenderTarget main) {
        if (!ready) {
            if (vao == 0) {
                vao = GL30.glGenVertexArrays();
            }
            copyProgram = program(COPY_DEPTH, "src");
            maskProgram = program(MASK, "glDepth", "rtDepth", "terrainDepth");
            maskProj = GL20.glGetUniformLocation(maskProgram, "proj");
            maskMaxDist = GL20.glGetUniformLocation(maskProgram, "maxDist");
            maskUseTerrain = GL20.glGetUniformLocation(maskProgram, "useTerrain");
            erodeProgram = program(ERODE, "mask");
            finalProgram = program(FINAL, "mask", "eroded", "glColor");
            for (int i = 0; i < QUERIES.length; i++) {
                QUERIES[i] = GL15.glGenQueries();
            }
            outFbo = GL30.glGenFramebuffers();
            ready = true;
            LOGGER.info("[Caustica] GL fallback ready: what only the game draws is kept over the traced picture");
        }
        if (main.width != width || main.height != height || depthTex == 0) {
            release();
            width = main.width;
            height = main.height;
            depthTex = texture(GL30.GL_R32F, GL11.GL_RED, GL11.GL_FLOAT);
            colorTex = texture(GL11.GL_RGBA8, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE);
            maskTex = texture(GL30.GL_R8, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE);
            erodeTex = texture(GL30.GL_R8, GL11.GL_RED, GL11.GL_UNSIGNED_BYTE);
            terrainTex = texture(GL30.GL_R32F, GL11.GL_RED, GL11.GL_FLOAT);
            terrainFbo = framebuffer(terrainTex);
            depthFbo = framebuffer(depthTex);
            colorFbo = framebuffer(colorTex);
            maskFbo = framebuffer(maskTex);
            erodeFbo = framebuffer(erodeTex);
        }
        return width > 0 && height > 0;
    }

    private static void release() {
        for (int fbo : new int[]{depthFbo, colorFbo, maskFbo, erodeFbo, terrainFbo}) {
            if (fbo != 0) {
                GL30.glDeleteFramebuffers(fbo);
            }
        }
        for (int tex : new int[]{depthTex, colorTex, maskTex, erodeTex, terrainTex}) {
            if (tex != 0) {
                GL11.glDeleteTextures(tex);
            }
        }
        depthFbo = colorFbo = maskFbo = erodeFbo = depthTex = colorTex = maskTex = erodeTex = terrainFbo = terrainTex = 0;
    }

    private static int texture(int internal, int format, int type) {
        int tex = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL30.GL_TEXTURE_MAX_LEVEL, 0);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internal, width, height, 0, format, type, (java.nio.ByteBuffer) null);
        return tex;
    }

    private static int framebuffer(int tex) {
        int fbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, tex, 0);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("framebuffer incomplete: 0x" + Integer.toHexString(status));
        }
        return fbo;
    }

    private static int program(String fragment, String... samplers) {
        return programWith(VERTEX, fragment, samplers);
    }

    private static int programWith(String vertex, String fragment, String... samplers) {
        int vs = shader(GL20.GL_VERTEX_SHADER, vertex);
        int fs = shader(GL20.GL_FRAGMENT_SHADER, fragment);
        int p = GL20.glCreateProgram();
        GL20.glAttachShader(p, vs);
        GL20.glAttachShader(p, fs);
        GL30.glBindFragDataLocation(p, 0, "o");
        GL20.glLinkProgram(p);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == 0) {
            throw new IllegalStateException("link failed: " + GL20.glGetProgramInfoLog(p));
        }
        GL20.glUseProgram(p);
        for (int i = 0; i < samplers.length; i++) {
            GL20.glUniform1i(GL20.glGetUniformLocation(p, samplers[i]), i);
        }
        return p;
    }

    private static int shader(int type, String source) {
        int s = GL20.glCreateShader(type);
        GL20.glShaderSource(s, source);
        GL20.glCompileShader(s);
        if (GL20.glGetShaderi(s, GL20.GL_COMPILE_STATUS) == 0) {
            throw new IllegalStateException("compile failed: " + GL20.glGetShaderInfoLog(s));
        }
        return s;
    }

    private static void fail(String what, Throwable t) {
        failed = true;
        LOGGER.error("[Caustica] GL fallback switched off for this session: {} failed", what, t);
    }

    /** Every piece of OpenGL state the passes change, read back and restored exactly (the game caches some). */
    private record GlState(int program, int vao, int readFbo, int drawFbo, int activeTexture, int[] textures,
                           int[] viewport, boolean depthTest, boolean blend, boolean cull, boolean scissor,
                           boolean stencil, boolean srgb, boolean depthMask, boolean[] colorMask) {
        static GlState save() {
            int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            int[] textures = new int[3];
            for (int unit = 0; unit < 3; unit++) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
                textures[unit] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            }
            GL13.glActiveTexture(active);
            int[] viewport = new int[4];
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
            byte[] mask = new byte[4];
            java.nio.ByteBuffer buffer = org.lwjgl.BufferUtils.createByteBuffer(4);
            GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, buffer);
            buffer.get(mask);
            GlState s = new GlState(GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM), GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING),
                    GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING), GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING),
                    active, textures, viewport, GL11.glIsEnabled(GL11.GL_DEPTH_TEST), GL11.glIsEnabled(GL11.GL_BLEND),
                    GL11.glIsEnabled(GL11.GL_CULL_FACE), GL11.glIsEnabled(GL11.GL_SCISSOR_TEST),
                    GL11.glIsEnabled(GL11.GL_STENCIL_TEST), GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB),
                    GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK), new boolean[]{mask[0] != 0, mask[1] != 0, mask[2] != 0, mask[3] != 0});
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL11.GL_STENCIL_TEST);
            GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
            GL11.glDepthMask(false);
            GL11.glColorMask(true, true, true, true);
            return s;
        }

        void restore() {
            GL30.glBindVertexArray(vao);
            GL20.glUseProgram(program);
            for (int unit = 0; unit < 3; unit++) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, textures[unit]);
            }
            GL13.glActiveTexture(activeTexture);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL11.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            set(GL11.GL_DEPTH_TEST, depthTest);
            set(GL11.GL_BLEND, blend);
            set(GL11.GL_CULL_FACE, cull);
            set(GL11.GL_SCISSOR_TEST, scissor);
            set(GL11.GL_STENCIL_TEST, stencil);
            set(GL30.GL_FRAMEBUFFER_SRGB, srgb);
            GL11.glDepthMask(depthMask);
            GL11.glColorMask(colorMask[0], colorMask[1], colorMask[2], colorMask[3]);
        }

        private static void set(int cap, boolean on) {
            if (on) {
                GL11.glEnable(cap);
            } else {
                GL11.glDisable(cap);
            }
        }
    }
}
