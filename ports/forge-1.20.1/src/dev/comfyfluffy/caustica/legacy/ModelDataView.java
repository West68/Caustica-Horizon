package dev.comfyfluffy.caustica.legacy;

import net.minecraft.core.BlockPos;
import net.minecraftforge.client.model.data.ModelData;

/** A view of the world that knows what block entities tell their models. */
public interface ModelDataView {
    ModelData getModelData(BlockPos pos);
}
