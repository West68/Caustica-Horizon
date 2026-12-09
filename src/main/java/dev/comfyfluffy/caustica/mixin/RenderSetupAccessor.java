package dev.comfyfluffy.caustica.mixin;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/**
 * Exposes {@link RenderSetup}'s package-private {@code textures} map (sampler name → texture binding).
 * The value type {@code RenderSetup.TextureBinding} is package-private, so it's returned raw and its
 * public {@code location()} accessor is invoked reflectively by the caller. Used to recover a render
 * type's {@code Sampler0} texture Identifier for LabPBR {@code _n}/{@code _s} lookup.
 *
 * <p>Also exposes the package-private {@code pipeline} so the entity collector can classify a render
 * type as alpha-blended (translucent) — via the pipeline's color-target blend function — for stochastic
 * entity transparency (slime / sulfur-cube shells, ghosts, …).
 */
@Mixin(RenderSetup.class)
public interface RenderSetupAccessor {
    @Accessor("textures")
    Map<String, ?> caustica$textures();

    @Accessor("textureTransform")
    net.minecraft.client.renderer.rendertype.TextureTransform caustica$textureTransform();

    //? if <26.4 {
    @Accessor("pipeline")
    RenderPipeline caustica$pipeline();
    //?} else {
    /*@Accessor("pipelineProvider")
    java.util.function.Function<net.minecraft.client.renderer.oit.OitStage, RenderPipeline> caustica$pipelineProvider();

    default RenderPipeline caustica$pipeline() {
        var provider = caustica$pipelineProvider();
        return provider != null ? provider.apply(net.minecraft.client.renderer.oit.OitStage.ACCUMULATE) : null;
    }
    *///?}
}
