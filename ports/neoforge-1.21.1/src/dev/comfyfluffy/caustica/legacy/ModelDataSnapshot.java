package dev.comfyfluffy.caustica.legacy;

import it.unimi.dsi.fastutil.longs.Long2ObjectFunction;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.neoforged.neoforge.client.model.data.ModelData;

/** What block entities tell their models. Taken on the render thread, read by the meshing threads. */
public record ModelDataSnapshot(Long2ObjectFunction<ModelData> data) {
    /** For the 3x3x3 sections that start at the given one. */
    public static ModelDataSnapshot of(ClientLevel level, int sectionX, int sectionY, int sectionZ) {
        return new ModelDataSnapshot(level.getModelDataManager().snapshotSectionRegion(
                sectionX, sectionY, sectionZ, sectionX + 2, sectionY + 2, sectionZ + 2));
    }

    public ModelData get(BlockPos pos) {
        ModelData found = data.get(pos.asLong());
        return found == null ? ModelData.EMPTY : found;
    }
}
