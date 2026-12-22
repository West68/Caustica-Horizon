"""Turns the full renderer of the main source tree into source for older game versions.

Most files are copied as they are. Renamed game classes are replaced everywhere; everything else is an exact edit
that must match a fixed number of times. If the main source changes so that an edit no longer fits, the build stops
instead of silently producing something else. Nothing in the main source tree is changed.
"""
import pathlib
import re

PACKAGE = pathlib.PurePosixPath("dev/comfyfluffy/caustica")
LEGACY = "dev.comfyfluffy.caustica.legacy."

# Replaced by classes of the same name in ports/*/src, or only needed for the game's own Vulkan backend.
EXCLUDED = re.compile(
    r"rt/(entity/(?!(VertexDisplacements|LightOwnerMask|RtEntities|RtEntityCapture|RtParticleCapture|HandProjection|HandCollision|RtDhLods|DhLod\w*|DhPackedQuads|DhQuadMesh|DhTerrainCoverage)[.])|overlay/|pipeline/(RtStreamline|RtDlssFg)|host/(MinecraftRtHost|ExternalRtHost)"
    r"|RtFramePresenter|RtUiOverlay|RtDeviceBringup|RtMfgDiagnostics|AftermathCapture|CausticaPerfLog)")
EXTRA = ["CausticaConfig.java", "client/CausticaJitter.java",
         # Distant Horizons LODs (DH 3.3 has the same core classes in every game version)
         "client/DhLodCapture.java", "client/DhPackedSourceQuads.java", "client/DhSnapshotStore.java",
         "client/DhWorldNamespaces.java", "mixin/DhLodRenderSectionMixin.java",
         # DH 3.4 block models: column shapes only if their faces cannot be captured
         "mixin/DhBlockModelMixin.java"]

# (qualified old name, qualified new name); a changed simple name is replaced as a whole word.
CLASSES = [
    ("net.fabricmc.loader.api.FabricLoader", LEGACY + "FabricLoader"),
    ("net.fabricmc.fabric.api.client.renderer.v1.mesh.MutableQuadView", LEGACY + "BlockQuad"),
    ("net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter", LEGACY + "BlockQuads"),
    ("net.fabricmc.fabric.api.client.renderer.v1.sprite.SpriteFinder", LEGACY + "SpriteFinder"),
    ("net.minecraft.client.renderer.block.BlockStateModelSet", "net.minecraft.client.renderer.block.BlockModelShaper"),
    ("net.minecraft.client.renderer.block.dispatch.BlockStateModel", "net.minecraft.client.resources.model.BakedModel"),
    ("net.minecraft.client.resources.model.geometry.BakedQuad", "net.minecraft.client.renderer.block.model.BakedQuad"),
    ("net.minecraft.client.renderer.block.BlockAndTintGetter", "net.minecraft.world.level.BlockAndTintGetter"),
    ("net.minecraft.client.renderer.chunk.ChunkSectionLayer", LEGACY + "ChunkSectionLayer"),
    ("net.minecraft.client.renderer.block.FluidRenderer", LEGACY + "FluidRenderer"),
    ("net.minecraft.client.renderer.block.FluidStateModelSet", LEGACY + "FluidStateModelSet"),
    ("net.minecraft.client.renderer.block.FluidModel", LEGACY + "FluidModel"),
    ("net.minecraft.client.model.geom.builders.UVPair", LEGACY + "UVPair"),
    ("net.minecraft.resources.Identifier", "net.minecraft.resources.ResourceLocation"),
    ("net.minecraft.util.ARGB", LEGACY + "ARGB"),
    ("com.mojang.blaze3d.textures.GpuTextureView", LEGACY + "GpuTextureView"),
    ("com.mojang.blaze3d.textures.GpuTexture", LEGACY + "GpuTexture"),
    ("com.mojang.blaze3d.vulkan.checkpoints.CheckpointExtension", LEGACY + "vulkan.CheckpointExtension"),
    ("com.mojang.blaze3d.vulkan.VulkanCommandEncoder", LEGACY + "vulkan.VulkanCommandEncoder"),
    ("com.mojang.blaze3d.vulkan.VulkanDevice", LEGACY + "vulkan.VulkanDevice"),
    ("com.mojang.blaze3d.vulkan.VulkanQueue", LEGACY + "vulkan.VulkanQueue"),
]
for _name in ("Arena", "FunctionDescriptor", "Linker", "MemorySegment", "SymbolLookup", "ValueLayout"):
    CLASSES.append(("java.lang.foreign." + _name, LEGACY + "ffi.NativeCalls." + _name))
CLASSES.append(("java.lang.invoke.MethodHandle", LEGACY + "ffi.NativeCalls.MethodHandle"))

# Imports that have no counterpart; the code using them is edited below.
DROPPED_IMPORTS = [
    "net.fabricmc.fabric.api.client.renderer.v1.Renderer", "net.minecraft.client.color.block.BlockTintSource",
    "net.minecraft.client.renderer.block.dispatch.BlockStateModelPart", "net.minecraft.client.renderer.block.BlockQuadOutput",
    "com.mojang.blaze3d.vertex.QuadInstance", "net.minecraft.data.AtlasIds", "net.minecraft.world.level.CardinalLighting",
    "net.minecraft.world.level.MoonPhase", "net.minecraft.world.attribute.EnvironmentAttributes",
    "com.mojang.blaze3d.opengl.GlTexture", "com.mojang.blaze3d.vulkan.VulkanGpuTexture",
    "com.mojang.blaze3d.vulkan.VulkanGpuTextureView", "com.mojang.blaze3d.vulkan.VulkanPhysicalDevice",
    "com.mojang.blaze3d.vulkan.VulkanUtils", "com.mojang.blaze3d.vulkan.VulkanBackend",
    "com.mojang.blaze3d.vulkan.init.VulkanFeature", "com.mojang.blaze3d.vulkan.init.VulkanPNextStruct",
    "org.spongepowered.asm.mixin.injection.invoke.arg.Args",
    "dev.comfyfluffy.caustica.mixin.GpuDeviceAccessor", "dev.comfyfluffy.caustica.mixin.CommandEncoderAccessor",
    "dev.comfyfluffy.caustica.mixin.SpriteContentsAccessor", "dev.comfyfluffy.caustica.mixin.TextureAtlasAccessor",
]

ORIGINAL_IMAGE = re.compile(r"\(\((?:dev\.comfyfluffy\.caustica\.mixin\.)?SpriteContentsAccessor\) ?"
                            r"([\w.]+(?:\(\))?(?:\.[\w]+\(\))*)\)\.caustica\$originalImage\(\)")


class Port:
    def __init__(self, text, name):
        self.text, self.name = text, name

    def sub(self, old, new, count=1):
        found = self.text.count(old)
        assert found == count, f"{self.name}: expected {count} x {old[:160]!r}, found {found}"
        self.text = self.text.replace(old, new)

    def method(self, start, new):
        """Replaces the method whose declaration starts with {start}, up to its closing brace."""
        assert self.text.count(start) == 1, f"{self.name}: {self.text.count(start)} x {start!r}"
        begin = self.text.index(start)
        at = self.text.index("{", begin)
        depth = 0
        for end in range(at, len(self.text)):
            depth += {"{": 1, "}": -1}.get(self.text[end], 0)
            if depth == 0:
                break
        assert depth == 0, f"{self.name}: no end of {start!r}"
        body = self.text[at:end]
        assert "'{'" not in body and "'}'" not in body, f"{self.name}: braces in literals of {start!r}"
        self.text = self.text[:begin] + new + self.text[end + 1:]


def composite(p):
    # HDR10 through the Vulkan presenter: its PQ world image goes to the present slot (extvk/ExtVkHdr).
    p.sub("            hdrWrittenThisFrame = CausticaConfig.Rt.Hdr.enabled();\n",
          "            hdrWrittenThisFrame = CausticaConfig.Rt.Hdr.enabled();\n"
          "            if (hdrWrittenThisFrame) dev.comfyfluffy.caustica.extvk.ExtVk.hdrCopy(cmd, hdrDisplayImage.image, displayW, displayH);\n")
    p.sub("import net.minecraft.client.Minecraft;\n", "import net.minecraft.client.Minecraft;\n"
          "import dev.comfyfluffy.caustica.legacy.LegacyGame;\nimport dev.comfyfluffy.caustica.legacy.LegacyTextures;\n")
    p.sub('    private static final ResourceLocation SUN_ID = ResourceLocation.withDefaultNamespace("sun");\n', "")
    p.sub("    private static final ResourceLocation[] MOON_IDS = createMoonIds();\n", "    private static final int MOON_PHASES = 8;\n")
    p.method("    private static ResourceLocation[] createMoonIds()", "")
    p.sub("MOON_IDS.length - 1", "MOON_PHASES - 1")
    p.method("    private static long celestialsAtlasView()",
             "    private static long celestialsAtlasView() {\n        return vkImageView(LegacyTextures.celestials());\n    }")
    p.method("    private static long blockAlbedoAtlasView()",
             "    private static long blockAlbedoAtlasView() {\n"
             "        return vkImageView(LegacyTextures.view(TextureAtlas.LOCATION_BLOCKS));\n    }")
    p.method("    private static long vkImageView(GpuTextureView view)",
             "    private static long vkImageView(GpuTextureView view) {\n"
             "        return dev.comfyfluffy.caustica.rt.host.RtHosts.imageView(view); // 0 until it can be shared; callers wait for it\n    }")
    p.method("    private static long vkImage(GpuTexture texture)",
             "    private static long vkImage(GpuTexture texture) {\n"
             '        throw new IllegalStateException("the game has no Vulkan images here");\n    }')
    p.sub("RenderSystem.getDevice().createCommandEncoder().submit();",
          "org.lwjgl.opengl.GL11.glFinish(); // the game may still be reading what we shared", 2)
    p.sub("(VulkanCommandEncoder) ((CommandEncoderAccessor) RenderSystem.getDevice().createCommandEncoder()).caustica$getBackend()",
          "VulkanCommandEncoder.unavailable()")
    p.sub("(VulkanCommandEncoder)((CommandEncoderAccessor)RenderSystem.getDevice().createCommandEncoder()).caustica$getBackend()",
          "VulkanCommandEncoder.unavailable()")
    p.sub("|| main.getColorTexture() == null", "|| LegacyGame.colorTexture(main) == null")
    p.sub("vkImage(main.getColorTexture())", "vkImage(LegacyGame.colorTexture(main))", 2)
    p.sub("getDeltaTracker()", "getTimer()", 5)
    p.sub("level.destructionProgress()", "LegacyGame.destructionProgress()")
    p.sub("ModelBakery.DESTROY_TYPES.get(stage)", "ModelBakery.BREAKING_LOCATIONS.get(stage)")
    # Frame generation: only called by the Vulkan swapchain.
    for start in ("    public RtImage fgInterpolate(", "    private boolean ensureFgFeature(", "    public boolean submitStreamlineFrame("):
        p.method(start, "")
    # The older versions have one celestial angle for everything; the moon is opposite the sun.
    p.sub("        var probe = mc.gameRenderer.mainCamera().attributeProbe();\n", "")
    p.sub("float sunAngle = probe.getValue(EnvironmentAttributes.SUN_ANGLE, partial) * (float) (Math.PI / 180.0);",
          "float sunAngle = LegacyGame.sunAngle(mc.level, partial);")
    p.sub("float moonAngle = probe.getValue(EnvironmentAttributes.MOON_ANGLE, partial) * (float) (Math.PI / 180.0);",
          "float moonAngle = sunAngle + (float) Math.PI;")
    p.sub("moonPhase = probe.getValue(EnvironmentAttributes.MOON_PHASE, partial).index();", "moonPhase = LegacyGame.moonPhase(mc.level);")
    p.sub("starAngle = probe.getValue(EnvironmentAttributes.STAR_ANGLE, partial) * (float) (Math.PI / 180.0);", "starAngle = sunAngle;")
    p.sub("starBrightness = probe.getValue(EnvironmentAttributes.STAR_BRIGHTNESS, partial);",
          "starBrightness = LegacyGame.starBrightness(mc.level, partial);")
    p.method("            if (celestialUvAtlasHandle != 0L) {\n                TextureAtlas atlas",
             "            if (celestialUvAtlasHandle != 0L) {\n"
             "                float[] sun = LegacyTextures.sunUv();\n"
             "                sunU0 = sun[0]; sunV0 = sun[1]; sunU1 = sun[2]; sunV1 = sun[3];\n"
             "                float[] moon = LegacyTextures.moonUv(moonPhase);\n"
             "                moonU0 = moon[0]; moonV0 = moon[1]; moonU1 = moon[2]; moonV1 = moon[3];\n"
             "            }")
    p.sub("mc.gameRenderer.mainCamera()", "mc.gameRenderer.getMainCamera()")
    p.sub("containing(camera.position())", "containing(camera.getPosition())")
    p.sub("((dev.comfyfluffy.caustica.mixin.ClientLevelAccessor) level).caustica$skyFlashTime()", "LegacyGame.skyFlashTime(level)")


def hosts(p):
    p.sub("    private static MinecraftRtHost minecraft;\n", "")
    p.method("    public static RtHost current()",
             "    public static RtHost current() {\n"
             "        return ExtVk.core() == null || ExtVk.fullFailed() ? null : external;\n    }")
    p.method("            if (!RenderSystem.getDevice().getDeviceInfo().isZZeroToOne())", "")
    p.method("            if (!(main.getColorTexture() instanceof GlTexture texture))", "")
    p.sub("external.core().endFrame(texture.glId(),", "external.core().endFrame(main.getColorTextureId(),")


def diagnostics(p):
    for start in ("    public static void addDeviceFaultExtension(", "    public static void addDeviceFaultFeature(",
                  "    public static void reportDeviceLost(VulkanDevice device", "    private static FaultSupport queryDeviceFaultSupport(",
                  "    private static boolean supportsNvDiagnostics(", "    private static synchronized void logStartup(",
                  "    private static void logMemoryAndQueues("):
        p.method(start, "")
    p.sub('    @SuppressWarnings("unchecked")\n\n', "")
    p.sub("        AftermathCapture.awaitCrashDump();\n", "")


def context(p):
    p.method("                if (instance.device != null) {\n                    VulkanDiagnostics", "                ")
    p.sub("                 else {\n                    VulkanDiagnostics.reportDeviceLost(instance.vk, what);\n                }",
          "                VulkanDiagnostics.reportDeviceLost(instance.vk, what);")


def residency(p):
    p.method("    public static void addExtensions(", "")


def accel(p):
    p.sub("VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_DATA_ACCESS_BIT_KHR", "VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_DATA_ACCESS_KHR", 2)


def section_builder(p):
    p.text = re.sub(r"\bVK_PIPELINE_STAGE_2_TRANSFER_BIT\b", "VK_PIPELINE_STAGE_2_ALL_TRANSFER_BIT", p.text)


def held_colors(p):
    p.sub("mc.getModelManager().getBlockStateModelSet().get(", "mc.getBlockRenderer().getBlockModelShaper().getBlockModel(")
    p.sub("    List<BlockStateModelPart> parts=new ArrayList<>();model.collectParts(RandomSource.create(0),parts);\n", "")
    p.sub("for(var part:parts){for(var q:part.getQuads(null))sprites.add(q.materialInfo().sprite());",
          "{var state=block.getBlock().defaultBlockState();for(var q:model.getQuads(state,null,RandomSource.create(0)))sprites.add(q.getSprite());")
    p.sub("for(var q:part.getQuads(side))sprites.add(q.materialInfo().sprite());}",
          "for(var q:model.getQuads(state,side,RandomSource.create(0)))sprites.add(q.getSprite());}")
    pixels(p, 1)


def held_lights(p):
    p.sub("BuiltInRegistries.BLOCK.getValue(", "BuiltInRegistries.BLOCK.get(")
    p.sub("getDeltaTracker()", "getTimer()")


def pixels(p, count):
    """The older getPixelRGBA really returns ABGR, so every read goes through a conversion to ARGB."""
    p.text, found = re.subn(r"\b(\w+)\.getPixel\(", r"dev.comfyfluffy.caustica.legacy.LegacyGame.pixelArgb(\1, ", p.text)
    assert found == count, f"{p.name}: expected {count} pixel reads, found {found}"


def semantics(p):
    p.sub("Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(state)",
          "Minecraft.getInstance().getBlockRenderer().getBlockModelShaper().getBlockModel(state)")
    p.sub("            List<BlockStateModelPart> parts = new ArrayList<>();\n"
          "            model.collectParts(RandomSource.create(mixSeed(state.hashCode(), probe)), parts);\n", "")
    p.method("            for (BlockStateModelPart part : parts)",
             "            long seed = mixSeed(state.hashCode(), probe);\n"
             "            collectQuads(model.getQuads(state, null, RandomSource.create(seed)), light, sprites);\n"
             "            for (Direction direction : DIRECTIONS) {\n"
             "                collectQuads(model.getQuads(state, direction, RandomSource.create(seed)), light, sprites);\n"
             "            }")
    p.sub("quad.materialInfo().sprite()", "quad.getSprite()")


def block_materials(p):
    pixels(p, 2)
    p.sub("!candidate.sprite.contents().isAnimated()", "!dev.comfyfluffy.caustica.legacy.LegacyGame.animated(candidate.sprite.contents())")
    p.sub("((TextureAtlasAccessor) atlas).caustica$sprites()", "List.copyOf(atlas.getTextures().values())")


def omm(p):
    pixels(p, 1)
    p.sub("sprite.transparency().isOpaque()", "dev.comfyfluffy.caustica.legacy.LegacyGame.opaque(sprite.contents())")
    p.sub("sprite.isAnimated()", "dev.comfyfluffy.caustica.legacy.LegacyGame.animated(sprite.contents())")
    p.sub("contents.isAnimated()", "dev.comfyfluffy.caustica.legacy.LegacyGame.animated(contents)", 2)
    p.sub("var frames = contents.getUniqueFrames();", "var frames = dev.comfyfluffy.caustica.legacy.LegacyGame.frames(contents);")


def terrain(p):
    p.sub("level.getMinY()", "level.getMinBuildHeight()", 2)
    p.sub("mc.getModelManager().getBlockStateModelSet(), mc.getModelManager().getFluidStateModelSet(),",
          "mc.getBlockRenderer().getBlockModelShaper(), new FluidStateModelSet(),")
    p.sub("mc.getAtlasManager().getAtlasOrThrow(AtlasIds.BLOCKS).spriteFinder()", "new SpriteFinder()")


def mesher(p):
    p.sub("Renderer.get().quadEmitter(capture::putFabric)", "new BlockQuads(capture::putFabric)")
    p.sub("RandomSource.createThreadLocalInstance(0L)", "RandomSource.create(0L)")
    p.sub("modelSet.get(state)", "modelSet.getBlockModel(state)")
    p.sub("state.getOffset(m)", "state.getOffset(region, m)")
    p.sub("getPrecipitationAt(at,level.getSeaLevel())", "getPrecipitationAt(at)")  # no sea level argument before 1.21.2
    p.sub("model.emitQuads(blockEmitter, region, m, state, blockRandom, capture.cullTest);",
          "blockEmitter.emit(model, region, m, state, blockRandom, capture.cullTest);")
    p.method("                BlockTintSource src = blockColors.getTintSource(state, tintIndex);\n                if (src != null)",
             "                int rgb = blockColors.getColor(state, view, pos, tintIndex); // -1 (white) when there is no tint\n"
             "                tr *= ((rgb >> 16) & 0xFF) * (1f / 255f);\n"
             "                tg *= ((rgb >> 8) & 0xFF) * (1f / 255f);\n"
             "                tb *= (rgb & 0xFF) * (1f / 255f);")
    p.sub("!sprite.contents().transparency().isOpaque()", "!dev.comfyfluffy.caustica.legacy.LegacyGame.opaque(sprite.contents())")
    p.sub("BlockState neighbor = view.getBlockState(cullPos.setWithOffset(pos, direction));\n"
          "            return !Block.shouldRenderFace(state, neighbor, direction);",
          "return !Block.shouldRenderFace(state, view, pos, direction, cullPos.setWithOffset(pos, direction));")
    p.sub("b != net.minecraft.world.level.block.Blocks.BUSH && ", "")
    p.sub("@Override public VertexConsumer setLineWidth", "public VertexConsumer setLineWidth")


def fluids(p):
    p.sub("state.getFaceOcclusionShape(direction)",
          "state.getFaceOcclusionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO, direction)")
    p.sub("Shapes.blockOccludes(", "Shapes.blockOccudes(", 2)
    p.sub("fluidModels.get(fluidState)", "fluidModels.get(fluidState, level, pos)")
    p.sub("        BlockTintSource tintSource = model.tintSource();\n"
          "        int tintColor = tintSource != null ? tintSource.colorInWorld(blockState, level, pos) : -1;\n",
          "        int tintColor = model.tint();\n")
    p.sub("model.stillMaterial().sprite()", "model.still()", 2)
    p.sub("model.flowingMaterial().sprite()", "model.flowing()", 2)


def snapshots(p):
    p.sub("        private final CardinalLighting cardinalLighting;\n",
          "        private final dev.comfyfluffy.caustica.legacy.ModelDataSnapshot modelData;\n")
    p.sub("            this.cardinalLighting = level.cardinalLighting();\n",
          "            this.modelData = dev.comfyfluffy.caustica.legacy.ModelDataSnapshot.of(level, minSectionX, minSectionY, minSectionZ);\n")
    p.method("        public CardinalLighting cardinalLighting()",
             "        public float getShade(net.minecraft.core.Direction direction, boolean shade) {\n"
             "            return level.getShade(direction, shade);\n        }\n\n"
             "        @Override\n"
             "        public net.neoforged.neoforge.client.model.data.ModelData getModelData(BlockPos pos) {\n"
             "            return modelData.get(pos);\n        }")
    p.method("        @Override\n        public boolean hasBiomes()", "")
    p.method("        @Override\n        public Holder<Biome> getBiomeFabric(", "")
    p.sub("public int getMinY() {\n            return level.getMinY();", "public int getMinBuildHeight() {\n            return level.getMinBuildHeight();")


def waving(p):
    p.sub("b == Blocks.BUSH || b == Blocks.FIREFLY_BUSH\n                || b == Blocks.SHORT_DRY_GRASS || b == Blocks.TALL_DRY_GRASS || ", "")


def dh_lods(p):
    # Without Distant Horizons nothing of this runs, not even the VRAM budget queries.
    p.sub("    public static final int MAX_SECTIONS=4096;\n",
          "    public static final int MAX_SECTIONS=4096;\n"
          "    private static final boolean DH_PRESENT=dhPresent();\n"
          "    private static boolean dhPresent(){try{Class.forName(\"com.seibel.distanthorizons.core.render.QuadTree.LodRenderSection\",false,RtDhLods.class.getClassLoader());"
          "dev.comfyfluffy.caustica.CausticaMod.LOGGER.info(\"[Caustica RT] Distant Horizons found: its LODs are ray traced (flat colours)\");return true;}"
          "catch(Throwable absent){return false;}}\n")
    p.sub("if(level==null||!CausticaConfig.Rt.Visuals.DH_LODS.value()", "if(level==null||!DH_PRESENT||!CausticaConfig.Rt.Visuals.DH_LODS.value()")
    p.sub("mc.level.getMinY()", "mc.level.getMinBuildHeight()")
    p.sub("com.mojang.blaze3d.systems.RenderSystem.getDevice().createCommandEncoder().submit();", "org.lwjgl.opengl.GL11.glFinish();")


def dh_materials(p):
    p.sub("Minecraft.getInstance().getModelManager().getBlockStateModelSet()",
          "Minecraft.getInstance().getBlockRenderer().getBlockModelShaper()")
    p.sub("models.get(state).particleMaterial().sprite()", "models.getBlockModel(state).getParticleIcon()")


EDITS = {
    "rt/entity/RtDhLods.java": dh_lods,
    "rt/entity/DhLodMaterials.java": dh_materials,
    "rt/RtComposite.java": composite,
    "rt/RtContext.java": context,
    "rt/RtMemoryResidency.java": residency,
    "rt/VulkanDiagnostics.java": diagnostics,
    "rt/HeldLightColors.java": held_colors,
    "rt/RtHeldLights.java": held_lights,
    "rt/accel/RtAccel.java": accel,
    "rt/host/RtHosts.java": hosts,
    "rt/material/RtEmissionSemantics.java": semantics,
    "rt/material/RtBlockMaterials.java": block_materials,
    "rt/material/RtMaterialRegistry.java": lambda p: pixels(p, 1),
    "rt/terrain/RtTerrain.java": terrain,
    "rt/terrain/SpriteAlpha.java": lambda p: pixels(p, 1),
    "rt/terrain/RtTerrainMesher.java": mesher,
    "rt/terrain/RtTerrainOmm.java": omm,
    "rt/terrain/RtFluidMesher.java": fluids,
    "rt/terrain/RtSectionBuilder.java": section_builder,
    "rt/terrain/RtSectionSnapshots.java": snapshots,
    "rt/terrain/RtWaving.java": waving,
}


def entity_capture(p):
    for start in ("    public void addBakedQuad(", "    void addFoilQuad(", "    private static float quadUv("):
        p.method(start, "")
    p.sub("@Override public VertexConsumer setLineWidth", "public VertexConsumer setLineWidth")


def particle_capture(p):
    p.sub("@Override public VertexConsumer setLineWidth", "public VertexConsumer setLineWidth")


def entities(p):
    """Geometry reuse, motion and memory handling stay; only the code that asks the game to draw is replaced."""
    p.sub("import dev.comfyfluffy.caustica.CausticaMod;\n", "import dev.comfyfluffy.caustica.CausticaMod;\n"
          "import dev.comfyfluffy.caustica.extvk.ExtVkMonitor;\nimport dev.comfyfluffy.caustica.rt.host.RtHosts;\n")
    for name in ("mixin.ParticleGroupAccessor",):
        p.sub("import dev.comfyfluffy.caustica." + name + ";\n", "")
    for name in ("client.particle.ParticleGroup", "client.renderer.blockentity.state.BlockEntityRenderState",
                 "client.renderer.entity.state.EntityRenderState", "client.renderer.state.level.CameraRenderState",
                 "client.renderer.state.level.QuadParticleRenderState"):
        p.sub("import net.minecraft." + name + ";\n", "")
    p.sub("    private CameraRenderState cameraState;\n",
          "    private Vec3 cameraPos = Vec3.ZERO;\n"
          "    /** Renderers that have thrown; they are left alone until the next resource reload. */\n"
          "    private final java.util.Set<Object> brokenRenderers = new java.util.HashSet<>();\n")
    p.sub("    private final QuadParticleRenderState particleScratch = new QuadParticleRenderState();\n", "")
    p.sub("    private final net.minecraft.client.renderer.state.level.WeatherRenderState weatherCapture="
          "new net.minecraft.client.renderer.state.level.WeatherRenderState();\n", "")
    p.sub("    private static final java.lang.invoke.MethodHandle ASYNC_GPU_QUEUE = asyncGpuQueueHandle();\n", "")
    for start in ("    private static java.lang.invoke.MethodHandle asyncGpuQueueHandle(",
                  '    @SuppressWarnings("unchecked")\n    private static Queue<? extends Particle> asyncGpuParticles(',
                  "    private void captureCameraBody(", "    private void captureNameTag(",
                  "    private void captureFancyWorldAnimations(", "    public Quaternionf cameraOrientation("):
        p.method(start, "")
    p.sub('m.getName().equals("getLightCoords")', 'm.getName().equals("getLightColor")')
    p.sub("Minecraft.getInstance().gameRenderer.mainCamera().position()", "Minecraft.getInstance().gameRenderer.getMainCamera().getPosition()")
    p.method("    private void setCamera(",
             "    private void setCamera(double camX, double camY, double camZ, Matrix4f projection, Matrix4f viewRotation) {\n"
             "        cameraPos = new Vec3(camX, camY, camZ);\n    }")
    p.sub("        previousHand=null;RtFirstPerson.onReload();\n        collector.clearCaches();\n",
          "        previousHand=null;\n        brokenRenderers.clear();\n        SELF_LIT_PARTICLES.clear();\n")
    p.sub("        retainedGeometryBytes = 0L;\n        collector.clearCaches();\n", "        retainedGeometryBytes = 0L;\n        collector.discard();\n")

    # beginFrame: only what exists here.
    p.sub("getDeltaTracker()", "getTimer()")
    p.sub("        if(captureEntities)dev.comfyfluffy.caustica.client.BetterPlayerModelCompat.beginWorldFrame(partial);\n"
          "        if(captureEntities)RtEmfReplayScope.suspendLodForCapture();\n",
          "        if(captureEntities)dev.comfyfluffy.caustica.legacy.EmfLod.suspend();\n")
    # The hands are drawn by the loader before the world is traced (RtFirstPerson); this always has their projection.
    p.sub("mc.gameRenderer.gameRenderState().levelRenderState.cameraRenderState.hudFov", "70f")
    # Rain sheets: the rain-veil instance, with the columns laid out as these versions' own weather pass does.
    p.method("    private void captureRainVeil(", """    private void captureRainVeil(RtContext ctx, FrameBuild build, Minecraft mc, float partial) {
        rainVeilActive=false;
        if(!rainVeilSplit || build.full() || mc.level==null || mc.level.getRainLevel(partial)<=0)return;
        rainVeilSplit=false;
        Camera cam = mc.gameRenderer.getMainCamera();
        if (cam == null) return;
        var camPos=cam.getPosition();
        capture.reset();
        particleDisp.clear();
        try {
            capture.currentAlphaBucket=RtAccel.ENTITY_BUCKET_ANY_HIT;capture.clearUvRemap();capture.currentOrder=0;
            capture.currentTexSlot=RtEntityTextures.INSTANCE.slotFor(dev.comfyfluffy.caustica.legacy.LegacyWeather.RAIN);
            particleCapture.rainStyle(true);
            particleCapture.weatherStyle(true,camPos.x,camPos.y,camPos.z,System.nanoTime()/1.0e9);
            dev.comfyfluffy.caustica.legacy.LegacyWeather.columns(mc,partial,camPos,false,
                    (x,y,z,u,v,c,l)->particleCapture.addVertex(x,y,z).setUv(u,v).setColor(c).setLight(l));
            particleCapture.flush();
        } finally {
            particleCapture.rainStyle(false);
            particleCapture.weatherStyle(false,0,0,0,0);
        }
        if(capture.isEmpty())return;
        for(int i=0;i<capture.verts.size()/3;i++) {particleDisp.add(0);particleDisp.add(0);particleDisp.add(0);particleDisp.add(0);}
        long dispAddr = uploadDisp(ctx, build, particleDisp);
        appendCapture(ctx, build, new Motion(dispAddr, 0f, 0f, 0f), -1, PARTICLE_BIT, RAIN_VEIL_MASK, IDENTITY);
        rainVeilActive=true;
    }""")
    # Model particles (item pickup, elder guardian): they draw through the game's shared buffer source, which the
    # loader points at the capture for the moment (SharedBuffers); vertices are camera-relative, as in 26.2.
    p.method("    private void captureModelParticles(", """    private void captureDirectDraws(RtContext ctx,FrameBuild build,Minecraft mc,int rbx,int rby,int rbz,boolean emissive) {
        if(build.full()||!dev.comfyfluffy.caustica.legacy.SharedBuffers.pending.getAsBoolean())return;
        Camera cam=mc.gameRenderer.getMainCamera();
        if(cam==null)return;
        var cp=cam.getPosition();
        int count;
        capture.reset();
        collector.begin(capture);
        try {
            capture.emissionFloor=emissive?0.6f:0f; // before the faces complete
            count=dev.comfyfluffy.caustica.legacy.SharedBuffers.replay.applyAsInt(collector,emissive);
            collector.end();
        } catch(RuntimeException e) {
            RtHosts.error(ExtVkMonitor.Module.ENTITIES,"mods' direct draws failed this frame",e);
            return;
        } finally {
            capture.emissionFloor=0f;
            collector.discard();
        }
        if(count==0||capture.isEmpty()||!hasFiniteGeometry())return;
        var placement=translationTransform((float)(cp.x-rbx),(float)(cp.y-rby),(float)(cp.z-rbz));
        appendCapture(ctx,build,new Motion(0L,0f,0f,0f),-1,ENTITY_BIT,MASK_ALL,placement);
        build.logicalCount+=count;
        RtFrameStats.FRAME.count("directDrawsCaptured",count);
    }

    private void captureModelParticles(RtContext ctx,FrameBuild build,Minecraft mc,float partial,
            int rbx,int rby,int rbz,Matrix4f projection,Matrix4f viewRotation) {
        if(!particlesEnabled() || build.full())return;
        Camera cam=mc.gameRenderer.getMainCamera();
        if(cam==null)return;
        Queue<Particle> custom=((ParticleEngineAccessor)mc.particleEngine).caustica$particles().get(ParticleRenderType.CUSTOM);
        if(custom==null||custom.isEmpty())return;
        var cp=cam.getPosition();
        int count=0;
        capture.reset();
        collector.begin(capture);
        dev.comfyfluffy.caustica.legacy.SharedBuffers.begin.accept(collector);
        try {
            for(Particle particle:custom) {
                if(count>=64)break;
                if(particle.getClass()!=net.minecraft.client.particle.ItemPickupParticle.class
                        && particle.getClass()!=net.minecraft.client.particle.MobAppearanceParticle.class)continue;
                if(brokenRenderers.contains(particle.getClass()))continue;
                try {
                    particle.render(null,cam,partial); // both draw through the shared buffer source, not this one
                    count++;
                } catch(RuntimeException e) {
                    brokenRenderers.add(particle.getClass());
                    RtHosts.error(ExtVkMonitor.Module.ENTITIES,"model particle "+particle.getClass().getName()
                            +" failed and is skipped until the next resource reload",e);
                }
            }
            collector.end();
        } finally {
            dev.comfyfluffy.caustica.legacy.SharedBuffers.end.run();
            collector.discard();
        }
        // A pickup animation can scale a quad to zero or produce a non-finite pose; such geometry never reaches a BLAS.
        if(count==0||capture.isEmpty()||!hasFiniteGeometry())return;
        var placement=translationTransform((float)(cp.x-rbx),(float)(cp.y-rby),(float)(cp.z-rbz));
        appendCapture(ctx,build,new Motion(0L,0f,0f,0f),-1,ENTITY_BIT,PARTICLE_MASK,placement);
        build.logicalCount+=count;
        RtFrameStats.FRAME.count("modelParticlesCaptured",count);
    }""")
    # Mods' direct OpenGL draws kept by the loader (forge/DirectDraws), camera-relative like the particles above;
    # those drawn without the light map are full bright in the game, so they keep that as emission.
    p.sub("captureModelParticles(ctx,build,mc,partial,rbx,rby,rbz,projection,viewRotation);",
          "captureModelParticles(ctx,build,mc,partial,rbx,rby,rbz,projection,viewRotation);\n"
          "            captureDirectDraws(ctx,build,mc,rbx,rby,rbz,false);\n"
          "            captureDirectDraws(ctx,build,mc,rbx,rby,rbz,true);")
    p.method('            try (RtFrameStats.Scope ignored = RtFrameStats.FRAME.stage("entity.fwaAnimations"))', "")

    p.sub(" finally {\n            RtEmfReplayScope.restoreLodAfterCapture();\n"
          "            dev.comfyfluffy.caustica.client.BetterPlayerModelCompat.endWorldFrame();\n        }",
          " finally {\n            dev.comfyfluffy.caustica.legacy.EmfLod.restore();\n        }")

    p.method("    private void captureEntities(", """    private void captureEntities(RtContext ctx, FrameBuild build, Minecraft mc, ClientLevel level, float partial, int rbx, int rby, int rbz) {
        EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
        Entity cameraEntity = mc.getCameraEntity();
        Camera camera = mc.gameRenderer.getMainCamera();
        boolean firstPerson = !camera.isDetached();
        curVerts.clear();
        org.joml.Vector3fc forward = camera.getLookVector();
        int captured = 0;
        for (Entity entity : level.entitiesForRendering()) {
            if (build.full() || captured >= maxOrdinaryEntities()) {
                break;
            }
            if (entity == cameraEntity && entity.isSpectator()
                    || entity.isInvisible() && !invisibleArmorStandWearsSomething(entity)
                    || brokenRenderers.contains(entity.getType())) {
                continue;
            }
            boolean self = entity == cameraEntity && firstPerson;
            int mask = LightOwnerMask.receiver(self ? MASK_SECONDARY | MASK_WATER_BODY : MASK_ALL, entity == mc.player,
                    dev.comfyfluffy.caustica.CausticaConfig.Rt.Visuals.HELD_SELF_SHADOW.value());
            int id = entity.getId();
            EntityPrev prev = prevVerts.get(id);
            float time = mc.getTimer().getGameTimeDeltaPartialTick(!level.tickRateManager().isEntityFrozen(entity));
            if (!self && entity != mc.player && throttledThisFrame(entity, id, time, forward)
                    && reemitLast(ctx, build, entity, id, prev, mask, time, rbx, rby, rbz)) {
                build.logicalCount++;
                RtFrameStats.FRAME.count("entityThrottled", 1);
                captured++;
                continue;
            }
            boolean fresh = entity.tickCount == 0; // no earlier position yet, like the game does it
            double ix = fresh ? entity.getX() : net.minecraft.util.Mth.lerp(time, entity.xOld, entity.getX());
            double iy = fresh ? entity.getY() : net.minecraft.util.Mth.lerp(time, entity.yOld, entity.getY());
            double iz = fresh ? entity.getZ() : net.minecraft.util.Mth.lerp(time, entity.zOld, entity.getZ());
            capture.reset(prev != null ? prev.size / 3 : 0);
            resetPoseStack(entityPoseStack);
            boolean restoreSelfPass = self && dev.comfyfluffy.caustica.legacy.PlayerAnimatorCompat.isFirstPersonModelActive(entity);
            boolean prevSelfPass = restoreSelfPass && dev.comfyfluffy.caustica.legacy.PlayerAnimatorCompat.setFirstPersonPass(false);
            collector.begin(capture);
            try {
                // Around the entity itself; its place in the world is in the instance transform.
                dispatcher.render(entity, 0.0, 0.0, 0.0, net.minecraft.util.Mth.lerp(time, entity.yRotO, entity.getYRot()),
                        time, entityPoseStack, collector, dispatcher.getPackedLightCoords(entity, time));
                collector.end();
                if (entity instanceof net.minecraft.world.entity.LivingEntity) {
                    // As in 26.2 (RtEntityCollector): mobs wear coplanar shells (a villager's hat and jacket, armour);
                    // indirect and light rays must alpha-test them and start outside, or the empty hat texels black
                    // the whole head out.
                    for (int p = 0; p < capture.prim.size(); p += 12) {
                        capture.prim.set(p + 9, Float.intBitsToFloat(Float.floatToRawIntBits(capture.prim.getFloat(p + 9)) | 4096));
                    }
                } else if (entity instanceof net.minecraft.world.entity.decoration.ItemFrame) {
                    // 2D items in item frames are cutout quads hovering right in front of the leather backing;
                    // preserve cutout alpha-testing on indirect rays without shifting sun shadows (armorSkinLit).
                    for (int p = 0; p < capture.prim.size(); p += 12) {
                        capture.prim.set(p + 9, Float.intBitsToFloat(Float.floatToRawIntBits(capture.prim.getFloat(p + 9)) | 32768));
                    }
                }
            } catch (Exception e) {
                // One broken renderer, often of another mod, must not end ray tracing.
                brokenRenderers.add(entity.getType());
                RtHosts.error(ExtVkMonitor.Module.ENTITIES, "the renderer of " + entity.getType() + " failed and is skipped until the next resource reload", e);
                continue;
            } finally {
                collector.discard();
                resetPoseStack(entityPoseStack);
                if (restoreSelfPass) {
                    dev.comfyfluffy.caustica.legacy.PlayerAnimatorCompat.setFirstPersonPass(prevSelfPass);
                }
            }
            if (capture.isEmpty()) {
                continue;
            }
            Motion motion = uploadVertexMotion(ctx, build, capture.verts, prev, ix, iy, iz);
            curVerts.put(id, storeEntityPrev(prev, capture.verts, ix, iy, iz));
            float x = (float) (ix - rbx);
            float y = (float) (iy - rby);
            float z = (float) (iz - rbz);
            if (!appendRigidReuse(ctx, build, motion, id, mask, x, y, z)) {
                appendCapture(ctx, build, motion, id, ENTITY_BIT, mask, translationTransform(x, y, z));
            }
            build.logicalCount++;
            RtFrameStats.FRAME.count("entitiesCaptured", 1);
            captured++;
        }
        if (firstPerson && cameraEntity != null && cameraEntity == mc.player
                && !cameraEntity.isSpectator()
                && !(cameraEntity instanceof net.minecraft.world.entity.LivingEntity living && living.isSleeping())
                && !brokenRenderers.contains(cameraEntity.getType())
                && !build.full()
                && dev.comfyfluffy.caustica.legacy.PlayerAnimatorCompat.isFirstPersonModelActive(cameraEntity)) {
            float fpTime = partial;
            boolean fresh = cameraEntity.tickCount == 0;
            double ix = fresh ? cameraEntity.getX() : net.minecraft.util.Mth.lerp(fpTime, cameraEntity.xOld, cameraEntity.getX());
            double iy = fresh ? cameraEntity.getY() : net.minecraft.util.Mth.lerp(fpTime, cameraEntity.yOld, cameraEntity.getY());
            double iz = fresh ? cameraEntity.getZ() : net.minecraft.util.Mth.lerp(fpTime, cameraEntity.zOld, cameraEntity.getZ());
            EntityPrev prev = prevVerts.get(CAMERA_BODY_KEY);
            capture.reset(prev != null ? prev.size / 3 : 0);
            resetPoseStack(entityPoseStack);
            collector.begin(capture);
            boolean prevPass = dev.comfyfluffy.caustica.legacy.PlayerAnimatorCompat.setFirstPersonPass(true);
            try {
                dispatcher.render(cameraEntity, 0.0, 0.0, 0.0,
                        net.minecraft.util.Mth.lerp(fpTime, cameraEntity.yRotO, cameraEntity.getYRot()),
                        fpTime, entityPoseStack, collector, dispatcher.getPackedLightCoords(cameraEntity, fpTime));
                collector.end();
                for (int p = 0; p < capture.prim.size(); p += 12) {
                    capture.prim.set(p + 9, Float.intBitsToFloat(Float.floatToRawIntBits(capture.prim.getFloat(p + 9)) | 4096));
                }
            } catch (Exception e) {
                RtHosts.error(ExtVkMonitor.Module.ENTITIES, "playerAnimator first-person arm capture failed", e);
            } finally {
                dev.comfyfluffy.caustica.legacy.PlayerAnimatorCompat.setFirstPersonPass(prevPass);
                collector.discard();
                resetPoseStack(entityPoseStack);
            }
            if (!capture.isEmpty()) {
                Motion motion = uploadVertexMotion(ctx, build, capture.verts, prev, ix, iy, iz);
                curVerts.put(CAMERA_BODY_KEY, storeEntityPrev(prev, capture.verts, ix, iy, iz));
                int fpMask = MASK_PRIMARY | 0x20;
                float x = (float) (ix - rbx);
                float y = (float) (iy - rby);
                float z = (float) (iz - rbz);
                if (!appendRigidReuse(ctx, build, motion, CAMERA_BODY_KEY, fpMask, x, y, z)) {
                    appendCapture(ctx, build, motion, CAMERA_BODY_KEY, ENTITY_BIT, fpMask, translationTransform(x, y, z));
                }
                build.logicalCount++;
                RtFrameStats.FRAME.count("entitiesCaptured", 1);
            }
        }
        Int2ObjectOpenHashMap<EntityPrev> old = prevVerts;
        prevVerts = curVerts;
        curVerts = old;
    }""")

    p.sub("while (!poseStack.isEmpty())", "while (!poseStack.clear())")  # only tells whether one entry is left

    # Block entities.
    p.sub("        beDispatcher.prepare(cameraState.pos); // sets the camera for shouldRender / extract\n", "")
    p.sub("Vec3 cam = cameraState.pos;", "Vec3 cam = cameraPos;")
    p.sub("!RtPortalCapture.isPortal(be)", "!(be instanceof net.minecraft.world.level.block.entity.TheEndPortalBlockEntity)")
    p.sub("""            BlockEntityRenderState state = RtPortalCapture.extract(beDispatcher, be, partial, cameraState.pos);
            if (state == null) {
                return; // off-screen-only (beacon/end-gateway), distance-culled, or no renderer
            }
            collector.begin(capture, false);
""", """            var renderer = beDispatcher.getRenderer(be);
            boolean portal = be instanceof net.minecraft.world.level.block.entity.TheEndPortalBlockEntity;
            // Beacon beams are off-screen renderers too, but a column of light the ray tracer must keep.
            boolean beam = be instanceof net.minecraft.world.level.block.entity.BeaconBlockEntity;
            if (renderer == null) {
                beNote(be, "has no block entity renderer (only its block model can be traced)");
                return;
            }
            if (brokenRenderers.contains(be.getType()) || !be.hasLevel() || !be.getType().isValid(be.getBlockState())) {
                return;
            }
            // Vanilla's off-screen renderers are beams (beacon, end gateway); mods use the flag for big models
            // (TaCZ's gun smith and ammo tables), which must stay in the scene.
            boolean modded = beModded(be);
            if (!portal && (!modded && !beam && renderer.shouldRenderOffScreen(be) || !renderer.shouldRender(be, cameraPos))) {
                if (modded) beNote(be, "skipped: its renderer says it is not visible from here");
                return; // beacon beams and similar, too far away, or nothing to draw
            }
            collector.begin(capture);
""")
    p.sub("""        if (capture.isEmpty()) {
            return;
        }
        long key = be.getBlockPos().asLong();""", """        if (capture.isEmpty()) {
            beNote(be, "drawn, but nothing was captured (its render types or textures are not supported)");
            return;
        }
        if (beModded(be) || be instanceof net.minecraft.world.level.block.entity.TheEndPortalBlockEntity) beNote(be, "captured, " + capture.verts.size() / 3 + " vertices" + beBounds());
        long key = be.getBlockPos().asLong();""")
    # Night ghosts behind mod block entities: a mesh whose vertices come in a different order each frame gives
    # garbage per-vertex motion (RR then smears copies). A block entity part never moves half a block in a frame.
    p.sub("""                disp = VertexDisplacements.fill(capture.verts.elements(), capture.verts.size(), entry.prevVerts, beDispScratch);
""", """                disp = VertexDisplacements.fill(capture.verts.elements(), capture.verts.size(), entry.prevVerts, beDispScratch);
                float[] jump = disp.elements();
                for (int ji = 0; ji + 3 < disp.size(); ji += 4) {
                    if (jump[ji] * jump[ji] + jump[ji + 1] * jump[ji + 1] + jump[ji + 2] * jump[ji + 2] > 0.25f) {
                        beNote(be, "vertices jumped between frames (drawn in a different order); shown without motion vectors");
                        disp = null;
                        break;
                    }
                }
""")
    p.sub("    /** Re-mesh one block entity; rebuild its cached BLAS", """    private static final java.util.Set<String> BE_NOTES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static boolean beModded(BlockEntity be) {
        var id = net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
        return id != null && !"minecraft".equals(id.getNamespace());
    }

    /** The captured vertices' extent around the block (0..1 is the block itself); far outside means a wrong space. */
    private String beBounds() {
        float[] lo = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};
        float[] hi = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int i = 0; i < capture.verts.size(); i++) {
            float v = capture.verts.getFloat(i);
            lo[i % 3] = Math.min(lo[i % 3], v);
            hi[i % 3] = Math.max(hi[i % 3], v);
        }
        return String.format(java.util.Locale.ROOT, ", extent x %.2f..%.2f y %.2f..%.2f z %.2f..%.2f",
                lo[0], hi[0], lo[1], hi[1], lo[2], hi[2]);
    }

    /** Once per mod block entity type and outcome, so a missing mod block can be explained from the log. */
    private static void beNote(BlockEntity be, String what) {
        var id = net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
        if ((beModded(be) || be instanceof net.minecraft.world.level.block.entity.TheEndPortalBlockEntity) && BE_NOTES.add(id + " " + what.split(",")[0])) {
            dev.comfyfluffy.caustica.CausticaMod.LOGGER.info("[Caustica RT] block entity {}: {}", id, what);
        }
    }

    /** Re-mesh one block entity; rebuild its cached BLAS""")
    p.sub("            beDispatcher.submit(state, blockEntityPoseStack, collector, cameraState);\n",
          "            renderer.render(be, partial, blockEntityPoseStack, collector,\n"
          "                    net.minecraft.client.renderer.LevelRenderer.getLightColor(be.getLevel(), be.getBlockPos()),\n"
          "                    net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY);\n"
          "            collector.end();\n")
    p.sub("""        } catch (Throwable t) {
            throw new RuntimeException("RT block-entity capture failed", t); // propagate to composite() (see entity path)
        } finally {""", """        } catch (Exception e) {
            brokenRenderers.add(be.getType());
            RtHosts.error(ExtVkMonitor.Module.ENTITIES, "the renderer of " + be.getType().builtInRegistryHolder().key().location()
                    + " failed and is skipped until the next resource reload", e);
            return;
        } finally {""")
    p.sub("            capture.emissionFloor = 0f;\n            collector.begin(null, false);\n",
          "            capture.emissionFloor = 0f;\n            collector.discard();\n")

    # Particles.
    p.sub("Camera cam = mc.gameRenderer.mainCamera();", "Camera cam = mc.gameRenderer.getMainCamera();")
    p.sub("        Map<ParticleRenderType, ParticleGroup<?>> groups =\n"
          "                particlesEnabled() && particleLimit>0 ? ((ParticleEngineAccessor) mc.particleEngine).caustica$getParticleGroups() : java.util.Map.of();\n",
          "        Map<ParticleRenderType, Queue<Particle>> groups =\n"
          "                particlesEnabled() && particleLimit>0 ? ((ParticleEngineAccessor) mc.particleEngine).caustica$particles() : java.util.Map.of();\n")
    p.sub("Vec3 camPos = cam.position();", "Vec3 camPos = cam.getPosition();")
    p.sub("""            for (ParticleGroup<?> group : groups.values()) {
              Queue<? extends Particle> gpuQueue = asyncGpuParticles(group);
              for (int qi = 0; qi < (gpuQueue == null ? 1 : 2); qi++) {
                Queue<? extends Particle> queue = qi == 0 ? ((ParticleGroupAccessor) group).caustica$getParticles() : gpuQueue;
""", """            for (Map.Entry<ParticleRenderType, Queue<? extends Particle>> group : particleQueues(groups)) {
              net.minecraft.resources.ResourceLocation sheet = particleSheet(group.getKey());
              if (sheet != null) {
                int sheetSlot = RtEntityTextures.INSTANCE.slotFor(sheet);
                Queue<? extends Particle> queue = group.getValue();
""")
    p.sub("""                    particleScratch.clear();
                    sq.extract(particleScratch, cam, partial);
                    for (SingleQuadParticle.Layer layer : particleScratch.layers()) {
                        capture.currentTexSlot = RtEntityTextures.INSTANCE.slotForAtlas(layer.textureAtlasLocation());
                        particleScratch.buildLayer(layer, particleCapture);
                        particleCapture.flush();
                    }
""", """                    if (brokenRenderers.contains(p.getClass())) {
                        continue;
                    }
                    capture.currentTexSlot = sheetSlot;
                    try {
                        sq.render(particleCapture, cam, partial);
                        particleCapture.flush();
                        capture.requireCompleteQuads("particle");
                    } catch (Exception e) {
                        brokenRenderers.add(p.getClass());
                        RtHosts.error(ExtVkMonitor.Module.ENTITIES, "particle " + p.getClass().getName()
                                + " failed and is skipped until the next resource reload", e);
                        particleCapture.discard();
                        capture.discardPartialQuad();
                        capture.verts.size(vb);
                        capture.idx.size(ib);
                        capture.uvList.size(ub);
                        capture.prim.size(prb);
                        capture.alphaBuckets.size(abb);
                        continue;
                    }
""")
    p.sub("!frustum.pointInFrustum(particleCenterScratch[0] + rbx, particleCenterScratch[1] + rby, particleCenterScratch[2] + rbz)",
          "!frustum.isVisible(new net.minecraft.world.phys.AABB(particleCenterScratch[0] + rbx, particleCenterScratch[1] + rby,\n"
          "                                    particleCenterScratch[2] + rbz, particleCenterScratch[0] + rbx, particleCenterScratch[1] + rby,\n"
          "                                    particleCenterScratch[2] + rbz).inflate(1.0e-3))")
    # Snow joins the particle mesh before the particles (as in 26.2); rain becomes the rain veil (captureRainVeil).
    p.method("        if(mc.level.getRainLevel(partial)>0 && !build.full())", """        if(mc.level.getRainLevel(partial)>0 && !build.full()) {
            int start=capture.verts.size()/3;
            capture.currentAlphaBucket=RtAccel.ENTITY_BUCKET_ANY_HIT;capture.clearUvRemap();capture.currentOrder=0;
            rainVeilSplit=true;
            capture.currentTexSlot=RtEntityTextures.INSTANCE.slotFor(dev.comfyfluffy.caustica.legacy.LegacyWeather.SNOW);
            particleCapture.snowStyle(true);
            dev.comfyfluffy.caustica.legacy.LegacyWeather.columns(mc,partial,camPos,true,
                    (x,y,z,u,v,c,l)->particleCapture.addVertex(x,y,z).setUv(u,v).setColor(c).setLight(l));
            particleCapture.flush();
            particleCapture.snowStyle(false);
            for(int i=start;i<capture.verts.size()/3;i++) {particleDisp.add(0);particleDisp.add(0);particleDisp.add(0);particleDisp.add(0);}
        }""")
    p.sub("    private void captureParticles(", """    // AsyncParticles (Forge 1.20.1, GPU particles on) moves most billboard particles out of the vanilla map into
    // GpuParticleBehavior.gpuParticles and draws them with its own OpenGL renderer, which RT never saw: block-break
    // chips etc. only showed through the GL fallback layer, with its colours. Its queues are made for off-thread use.
    private static final java.lang.reflect.Field ASYNC_GPU_MAP;
    private static final java.lang.reflect.Method ASYNC_GPU_INSTANCE;
    static {
        java.lang.reflect.Field f = null; java.lang.reflect.Method m = null;
        try {
            Class<?> type = Class.forName("forge.fun.qu_an.minecraft.asyncparticles.client.core.particle.gpu_acceleration.GpuParticleBehavior");
            m = type.getMethod("getInstance");
            f = type.getField("gpuParticles");
            dev.comfyfluffy.caustica.CausticaMod.LOGGER.info("AsyncParticles GPU particles found; they are ray traced too");
        } catch (ClassNotFoundException e) {
            // AsyncParticles not installed.
        } catch (Throwable t) {
            dev.comfyfluffy.caustica.CausticaMod.LOGGER.warn("AsyncParticles GPU particles not reachable; they stay out of RT", t);
            f = null; m = null;
        }
        ASYNC_GPU_MAP = f; ASYNC_GPU_INSTANCE = m;
    }
    private static boolean asyncGpuFailed;

    /** The vanilla particle queues plus AsyncParticles' GPU queues (same render types, same particle classes). */
    @SuppressWarnings("unchecked")
    private static java.util.List<Map.Entry<ParticleRenderType, Queue<? extends Particle>>> particleQueues(
            Map<ParticleRenderType, Queue<Particle>> groups) {
        java.util.List<Map.Entry<ParticleRenderType, Queue<? extends Particle>>> all = new java.util.ArrayList<>();
        for (var e : groups.entrySet()) all.add(new java.util.AbstractMap.SimpleImmutableEntry<>(e.getKey(), e.getValue()));
        if (ASYNC_GPU_MAP != null && !asyncGpuFailed && !groups.isEmpty()) {
            try {
                Object gpu = ASYNC_GPU_MAP.get(ASYNC_GPU_INSTANCE.invoke(null));
                if (gpu instanceof Map<?, ?> map) for (var e : map.entrySet())
                    if (e.getKey() instanceof ParticleRenderType type && e.getValue() instanceof Queue<?> q && !q.isEmpty())
                        all.add(new java.util.AbstractMap.SimpleImmutableEntry<>(type, (Queue<? extends Particle>) q));
            } catch (Throwable t) {
                asyncGpuFailed = true;
                dev.comfyfluffy.caustica.CausticaMod.LOGGER.warn("AsyncParticles GPU particles: reading failed, left out of RT", t);
            }
        }
        return all;
    }

    /** Null for particles that draw themselves in their own way. */
    private static net.minecraft.resources.ResourceLocation particleSheet(ParticleRenderType type) {
        if (type == ParticleRenderType.TERRAIN_SHEET) {
            return net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS;
        }
        return type == ParticleRenderType.PARTICLE_SHEET_OPAQUE || type == ParticleRenderType.PARTICLE_SHEET_TRANSLUCENT
                || type == ParticleRenderType.PARTICLE_SHEET_LIT ? net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_PARTICLES : null;
    }

    private void captureParticles(""")


EDITS["rt/entity/RtEntityCapture.java"] = lambda p: (entity_capture(p), p.sub(
    "    /** Fail fast before a later submission",
    "    void discardPartialQuad() {\n        n = 0;\n    }\n\n    /** Fail fast before a later submission"))
EDITS["rt/entity/RtParticleCapture.java"] = lambda p: (particle_capture(p), p.sub(
    "    /** Forward the buffered vertex",
    "    /** After a particle has thrown: start again with the next one. */\n    void discard() {\n        pending = false;\n"
    "        quadVertex = 0;\n        skipQuad = false;\n    }\n\n    /** Forward the buffered vertex"))
EDITS["rt/entity/RtEntities.java"] = entities


def rename(text):
    native_calls = "java.lang.foreign." in text
    for old, new in CLASSES:
        if old == "java.lang.invoke.MethodHandle" and not native_calls:
            continue  # ordinary reflection
        simple_old, simple_new = old.rsplit(".", 1)[1], new.rsplit(".", 1)[1]
        uses = re.search(r"\b" + re.escape(old) + r"\b", text)
        text = re.sub(r"\b" + re.escape(old) + r"\b", lambda m: new, text)
        if uses and simple_old != simple_new:
            text = re.sub(r"(?<![\w.])" + simple_old + r"\b", lambda m: simple_new, text)
    for name in DROPPED_IMPORTS:
        text = text.replace("import " + name + ";\n", "")
    return ORIGINAL_IMAGE.sub(r"dev.comfyfluffy.caustica.legacy.LegacyGame.image(\1)", text)


def run(project, target):
    """Writes the converted files below target and returns them."""
    source = project / "src/main/java" / PACKAGE
    names = sorted({f.relative_to(source).as_posix() for d in ("extvk", "rt", "ngx") for f in (source / d).rglob("*.java")})
    names = [n for n in names if not EXCLUDED.match(n)] + EXTRA
    assert set(EDITS) <= set(names), f"edited files are missing: {set(EDITS) - set(names)}"
    written, changed = [], 0
    for name in names:
        raw = (source / name).read_text(encoding="utf-8").replace("\r\n", "\n")
        text = raw if name.startswith("extvk/") else rename(raw)
        if name in EDITS:
            port = Port(text, name)
            EDITS[name](port)
            text = port.text
        changed += text != raw
        out = target / PACKAGE / name
        out.parent.mkdir(parents=True, exist_ok=True)
        out.write_text(text, encoding="utf-8", newline="\n")
        written.append(out)
    print(f"converted {len(names)} files: {len(names) - changed} unchanged, {changed} adapted ({len(EDITS)} with exact edits)")
    return written
