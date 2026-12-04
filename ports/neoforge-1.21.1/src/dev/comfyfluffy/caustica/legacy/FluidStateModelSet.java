package dev.comfyfluffy.caustica.legacy;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ItemBlockRenderTypes;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.material.FluidState;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;

import java.util.function.Function;

/** Textures and colour of a fluid, including those of mods. */
public final class FluidStateModelSet {
    private final Function<ResourceLocation, TextureAtlasSprite> sprites =
            Minecraft.getInstance().getTextureAtlas(TextureAtlas.LOCATION_BLOCKS);

    public FluidModel get(FluidState state, BlockAndTintGetter view, BlockPos pos) {
        IClientFluidTypeExtensions type = IClientFluidTypeExtensions.of(state);
        return new FluidModel(sprites.apply(type.getStillTexture(state, view, pos)),
                sprites.apply(type.getFlowingTexture(state, view, pos)), type.getTintColor(state, view, pos),
                BlockQuads.layer(ItemBlockRenderTypes.getRenderLayer(state)));
    }
}
