"""Second step for Forge 1.20.1: turns the source for NeoForge 1.21.1 into source for Java 17 and the older game.

Works on the output of transform.py and on the hand-written 1.21.1 classes, so both versions share one source. As
there, every edit must match, or the build stops. The text still uses Mojang's names; srg.py renames the compiled
classes. Only names inside strings (mixins, reflection) are filled in here.
"""
import re

LEGACY = "dev.comfyfluffy.caustica.legacy."
JAVA17 = LEGACY + "Java17."

# 1.21.1 classes that ports/forge-1.20.1/src replaces.
REPLACED = {"neoforge/CausticaNeoForge.java", "neoforge/ExtVkBridge.java", "legacy/ModelDataSnapshot.java"}

PACKAGES = [
    ("net.neoforged.neoforge.client.model.data.", "net.minecraftforge.client.model.data."),
    ("net.neoforged.neoforge.client.extensions.common.", "net.minecraftforge.client.extensions.common."),
    ("net.neoforged.neoforge.client.", "net.minecraftforge.client."),
    ("net.neoforged.neoforgespi.", "net.minecraftforge.forgespi."),
    ("net.neoforged.fml.", "net.minecraftforge.fml."),
    ("dev.comfyfluffy.caustica.neoforge", "dev.comfyfluffy.caustica.forge"),
    # Only later Forge builds have these; the constructors exist in all of them.
    ("net.minecraft.resources.ResourceLocation.parse(", "new net.minecraft.resources.ResourceLocation("),
    ("ResourceLocation.fromNamespaceAndPath(", "new ResourceLocation("),
    ("ResourceLocation.withDefaultNamespace(", "new ResourceLocation("),
    ("ResourceLocation.parse(", "new ResourceLocation("),
    # Java 18 to 21
    ("Math.clamp(", JAVA17 + "clamp("),
    ("Float.floatToFloat16(", JAVA17 + "floatToFloat16("),
    ("Float.float16ToFloat(", JAVA17 + "float16ToFloat("),
]
PARTIAL = re.compile(r"(?:mc|Minecraft\.getInstance\(\))\.getTimer\(\)\.getGameTimeDeltaPartialTick\(false\)")
LEVEL_RENDERER = "net.minecraft.client.renderer.LevelRenderer"
BLOCK_CHANGED = ("(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;"
                 "Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/block/state/BlockState;I)V")


def accessor(owner, field):
    def edit(p, names):
        p.sub(f'@Accessor("{field}")', f'@Accessor(value = "{names.srg(owner, field)}", remap = false)')
    return edit


def level_renderer(p, names):
    for name, desc in (("blockChanged", BLOCK_CHANGED), ("setBlocksDirty", "(IIIIII)V"), ("allChanged", "()V")):
        p.sub(f'method = "{name}{desc}", at = @At("HEAD")',
              f'method = "{names.srg(LEVEL_RENDERER, name, desc)}{desc}", at = @At("HEAD"), remap = false')


def reload(p, names):
    desc = "()Ljava/util/concurrent/CompletableFuture;"
    p.sub(f'method = "reloadResourcePacks{desc}", at = @At("HEAD")',
          f'method = "{names.srg("net.minecraft.client.Minecraft", "reloadResourcePacks", desc)}{desc}", at = @At("HEAD"), remap = false')


def render_type_info(p, names):
    r = "net.minecraft.client.renderer."
    p.sub('getDeclaredField("name")', f'getDeclaredField("{names.srg(r + "RenderStateShard", "name")}")')
    p.sub('getDeclaredMethod("state")', f'getDeclaredMethod("{names.srg(r + "RenderType$CompositeRenderType", "state", "*")}")')
    for field in ("textureState", "transparencyState"):
        p.sub(f'getDeclaredField("{field}")', f'getDeclaredField("{names.srg(r + "RenderType$CompositeState", field)}")')
    p.sub('getDeclaredMethod("cutoutTexture")',
          f'getDeclaredMethod("{names.srg(r + "RenderStateShard$EmptyTextureStateShard", "cutoutTexture", "*")}")')


def entities(p, names):
    # Mods that draw into the game's shared buffers (TaCZ's tables) are captured too; see forge/CaptureBuffers.
    p.sub("            renderer.render(be, partial, blockEntityPoseStack, collector,",
          "            dev.comfyfluffy.caustica.forge.CaptureBuffers.begin(collector);\n"
          "            renderer.render(be, partial, blockEntityPoseStack, collector,")
    p.sub("            capture.emissionFloor = 0f;\n            collector.discard();",
          "            dev.comfyfluffy.caustica.forge.CaptureBuffers.end();\n"
          "            capture.emissionFloor = 0f;\n            collector.discard();")
    # The same for entities: TaCZ draws guns held by other players and mobs into the shared buffers as well.
    p.sub("            collector.begin(capture);\n            try {\n                // Around the entity itself",
          "            collector.begin(capture);\n            dev.comfyfluffy.caustica.forge.CaptureBuffers.begin(collector);\n"
          "            try {\n                // Around the entity itself")
    p.sub("            } finally {\n                collector.discard();\n                resetPoseStack(entityPoseStack);",
          "            } finally {\n                dev.comfyfluffy.caustica.forge.CaptureBuffers.end();\n"
          "                collector.discard();\n                resetPoseStack(entityPoseStack);")
    p.sub("float time = mc.getTimer().getGameTimeDeltaPartialTick(!level.tickRateManager().isEntityFrozen(entity));", "float time = partial;")
    p.sub("!(level.getChunk(cx, cz) instanceof LevelChunk chunk)", "!((Object) level.getChunk(cx, cz) instanceof LevelChunk chunk)")
    p.sub("be.getType().builtInRegistryHolder().key().location()",
          "net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType())")
    p.sub('m.getName().equals("getLightColor")',
          f'm.getName().equals("{names.srg("net.minecraft.client.particle.Particle", "getLightColor", "(F)I")}")')


def composite(p, names):
    p.sub("dark.getBlendFactor(living, partial)", "dark.getFactorData().map(f -> f.getFactor(living, partial)).orElse(1f)")


def snapshots(p, names):
    p.sub("static final class Region implements BlockAndTintGetter {",
          "static final class Region implements BlockAndTintGetter, dev.comfyfluffy.caustica.legacy.ModelDataView {")


def game(p, names):
    p.sub("    // ---- World ----\n", """    // ---- World ----

    private static float partialTick;

    /** The one the world was drawn with; the game's own value keeps running while it is paused. */
    public static void setPartialTick(float value) {
        partialTick = value;
    }

    public static float partialTick() {
        return partialTick;
    }
""")


def packed_tiles(p, names):
    p.sub(".getFirst()", ".get(0)", 3)


def method(owner, name, desc):
    """A mixin's method = "name(desc)" becomes the SRG name; the injector itself is not remapped."""
    def edit(p, names):
        p.sub(f'method = "{name}{desc}",', f'method = "{names.srg(owner, name, desc)}{desc}", remap = false,')
    return edit


def present_window(p, names):
    w = "com.mojang.blaze3d.platform.Window"
    p.sub('@Inject(method = "<init>", at', '@Inject(method = "<init>", remap = false, at')
    p.sub('@Redirect(method = "<init>", at', '@Redirect(method = "<init>", remap = false, at')
    p.sub('method = "updateVsync(Z)V",', f'method = "{names.srg(w, "updateVsync", "(Z)V")}(Z)V", remap = false,')


RENDERED = "(Lcom/mojang/blaze3d/vertex/BufferBuilder$RenderedBuffer;)V"


def buffer_uploader(p, names):
    for name in ("drawWithShader", "draw"):
        p.sub(f'method = "{name}{RENDERED}",',
              f'method = "{names.srg("com.mojang.blaze3d.vertex.BufferUploader", name, RENDERED)}{RENDERED}", remap = false,')


def buffer_source_flush(p, names):
    desc = "(Lnet/minecraft/client/renderer/RenderType;)V"
    srg = names.srg("net.minecraft.client.renderer.MultiBufferSource$BufferSource", "endBatch", desc)
    p.sub(f'method = "endBatch{desc}",', f'method = "{srg}{desc}", remap = false,', 2)


def animation_frames(p, names):
    """1.20.1 keeps the atlas's animation state elsewhere: TextureAtlas.animatedTextures holds
    TextureAtlasSprite.Ticker wrappers around SpriteContents.Ticker, and FrameInfo.index is a field."""
    p.sub("private static java.lang.reflect.Method indexMethod;",
          "private static java.lang.reflect.Field indexMethod;\n"
          "        private static Class<?> tickerClass;\n"
          "        private static final Map<Class<?>, java.lang.reflect.Field> WRAPPED = new java.util.HashMap<>();")
    p.method("static Map<Object, Object> statesByContents()", """static Map<Object, Object> statesByContents() throws ReflectiveOperationException {
            if (statesField == null) {
                statesField = net.minecraft.client.renderer.texture.TextureAtlas.class.getDeclaredField("f_118262_"); // animatedTextures
                statesField.setAccessible(true);
                tickerClass = Class.forName("net.minecraft.client.renderer.texture.SpriteContents$Ticker");
                Class<?> info = Class.forName("net.minecraft.client.renderer.texture.SpriteContents$AnimatedTexture");
                frameField = tickerClass.getDeclaredField("f_244631_"); frameField.setAccessible(true); // frame
                infoField = tickerClass.getDeclaredField("f_243921_"); infoField.setAccessible(true); // animationInfo
                framesField = info.getDeclaredField("f_243714_"); framesField.setAccessible(true); // frames
                ownerField = info.getDeclaredField("f_244362_"); ownerField.setAccessible(true); // this$0
                indexMethod = Class.forName("net.minecraft.client.renderer.texture.SpriteContents$FrameInfo").getDeclaredField("f_243751_"); // index
                indexMethod.setAccessible(true);
            }
            var atlas = net.minecraft.client.Minecraft.getInstance().getTextureManager()
                    .getTexture(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS);
            Map<Object, Object> byContents = new java.util.IdentityHashMap<>();
            for (Object entry : (List<?>) statesField.get(atlas)) {
                Object state = ticker(entry);
                if (state != null) byContents.put(ownerField.get(infoField.get(state)), state);
            }
            return byContents;
        }

        /** The SpriteContents.Ticker inside the atlas's wrapper (TextureAtlasSprite$1, or a mod's own). */
        private static Object ticker(Object entry) throws ReflectiveOperationException {
            if (entry == null || tickerClass.isInstance(entry)) return entry;
            Class<?> type = entry.getClass();
            if (!WRAPPED.containsKey(type)) {
                java.lang.reflect.Field found = null;
                for (java.lang.reflect.Field f : type.getDeclaredFields()) {
                    if (!java.lang.reflect.Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                        f.setAccessible(true);
                        if (tickerClass.isInstance(f.get(entry))) { found = f; break; }
                    }
                }
                WRAPPED.put(type, found);
            }
            java.lang.reflect.Field field = WRAPPED.get(type);
            Object value = field == null ? null : field.get(entry);
            return tickerClass.isInstance(value) ? value : null;
        }""")
    p.sub("return (int) indexMethod.invoke(frameInfo);", "return indexMethod.getInt(frameInfo);")


def fluid_uv(p, names):
    """1.20.1's TextureAtlasSprite.getU/getV take 0..16 (pixels of the sprite), later versions 0..1; without this
    flowing water and lava sample a sliver of their texture and look flat."""
    import re
    p.text = re.sub(r"(\w+Sprite|sprite)\.get([UV])\(", r"\1.get\2(16.0F * (", p.text)
    count = len(re.findall(r"\.get[UV]\(16\.0F \* \(", p.text))
    assert count == 13, f"{p.name}: {count} fluid UV calls"
    # close the added parenthesis: each call ends at the first ");" after it
    out, at = [], 0
    for m in re.finditer(r"\.get[UV]\(16\.0F \* \(", p.text):
        end = p.text.index(");", m.end())
        out.append(p.text[at:end] + ")")
        at = end
    out.append(p.text[at:])
    p.text = "".join(out)


EDITS = {
    "rt/terrain/RtFluidMesher.java": fluid_uv,
    "rt/material/RtMaterialRegistry.java": animation_frames,
    "mixin/AbstractTextureAccessor.java": accessor("net.minecraft.client.renderer.texture.AbstractTexture", "id"),
    "mixin/ClientLevelAccessor.java": accessor("net.minecraft.client.multiplayer.ClientLevel", "skyFlashTime"),
    "mixin/LevelRendererAccessor.java": accessor(LEVEL_RENDERER, "destructionProgress"),
    "mixin/ParticleEngineAccessor.java": accessor("net.minecraft.client.particle.ParticleEngine", "particles"),
    "mixin/TextureAtlasAccessor.java": accessor("net.minecraft.client.renderer.texture.TextureAtlas", "texturesByName"),
    "mixin/LevelRendererMixin.java": level_renderer,
    "mixin/MinecraftReloadMixin.java": reload,
    "legacy/RenderTypeInfo.java": render_type_info,
    "legacy/LegacyGame.java": game,
    "legacy/BlockQuads.java": lambda p, names: p.sub("view.getModelData(pos)", "((ModelDataView) view).getModelData(pos)"),
    "rt/entity/RtEntities.java": entities,
    "rt/entity/RtDhLods.java": lambda p, names: p.sub("server.getAverageTickTimeNanos()/1e6", "server.getAverageTickTime()"),
    "rt/RtComposite.java": composite,
    "rt/material/RtBlockMaterials.java": lambda p, names: p.sub(
        "atlas.getTextures()", "((dev.comfyfluffy.caustica.mixin.TextureAtlasAccessor) atlas).caustica$texturesByName()"),
    "rt/material/PackedMaterialTile.java": packed_tiles,
    "rt/terrain/RtTerrainMesher.java": lambda p, names: p.sub("Blocks.SHORT_GRASS", "Blocks.GRASS"),
    "rt/terrain/RtWaving.java": lambda p, names: p.sub("Blocks.SHORT_GRASS", "Blocks.GRASS"),
    "rt/terrain/RtSectionSnapshots.java": snapshots,
    # Vulkan presenting (ports/forge-1.20.1/src); see ports/PARKED.md
    "mixin/RenderBuffersMixin.java": method("net.minecraft.client.renderer.RenderBuffers", "bufferSource",
                                            "()Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;"),
    "mixin/WindowAccessor.java": accessor("com.mojang.blaze3d.platform.Window", "window"),
    "mixin/PresentWindowMixin.java": present_window,
    "mixin/PresentLoopMixin.java": method("net.minecraft.client.Minecraft", "runTick", "(Z)V"),
    # RenderSystem keeps its names in 1.20.1.
    "mixin/PresentSwapMixin.java": lambda p, names: p.sub('method = "flipFrame(J)V",', 'method = "flipFrame(J)V", remap = false,'),
    "forge/WorldOverlays.java": lambda p, names: p.sub(
        'getDeclaredMethod("shouldShowName",',
        f'getDeclaredMethod("{names.srg("net.minecraft.client.renderer.entity.EntityRenderer", "shouldShowName", "*")}",'),
    "mixin/PresentTargetMixin.java": method("com.mojang.blaze3d.pipeline.RenderTarget", "blitToScreen", "(II)V"),
    # Second compatibility layer (forge/DirectDraws)
    "mixin/BufferUploaderMixin.java": buffer_uploader,
    "mixin/BufferSourceFlushMixin.java": buffer_source_flush,
    "mixin/VertexBufferDrawMixin.java": method("com.mojang.blaze3d.vertex.VertexBuffer", "drawWithShader",
                                               "(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;Lnet/minecraft/client/renderer/ShaderInstance;)V"),
    "forge/DirectDraws.java": lambda p, names: p.sub(
        'getDeclaredField("byPath")',
        f'getDeclaredField("{names.srg("net.minecraft.client.renderer.texture.TextureManager", "byPath")}")'),
}


def convert(name, text, names, port_class, done):
    """name is relative to the caustica package. Adds it to {done} if it has edits of its own."""
    if name.startswith("extvk/"):
        return text
    for old, new in PACKAGES:
        text = text.replace(old, new)
    text = PARTIAL.sub(LEGACY + "LegacyGame.partialTick()", text)
    if "com.mojang.blaze3d.vertex.VertexConsumer" in text:
        text = text.replace("com.mojang.blaze3d.vertex.VertexConsumer", LEGACY + "VertexOutput")
        text = re.sub(r"\bVertexConsumer\b", "VertexOutput", text)
    if name in EDITS:
        port = port_class(text, name)
        EDITS[name](port, names)
        text = port.text
        done.add(name)
    if name.startswith("mixin/"):
        text = re.sub(r"@Mixin\((\w+)\.class\)", r"@Mixin(value = \1.class, remap = false)", text)
    return text
