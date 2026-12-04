package dev.comfyfluffy.caustica.legacy;

import com.mojang.blaze3d.vertex.VertexConsumer;

/** Only the types; the renderer has its own fluid mesher. */
public final class FluidRenderer {
    public interface Output {
        VertexConsumer getBuilder(ChunkSectionLayer layer);
    }

    public final FluidStateModelSet fluidModels;

    public FluidRenderer(FluidStateModelSet fluidModels) {
        this.fluidModels = fluidModels;
    }
}
