package dev.comfyfluffy.caustica.legacy;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraftforge.client.model.data.ModelData;
import net.minecraftforge.client.model.data.ModelDataManager;

import java.util.Map;

/** What block entities tell their models. Taken on the render thread, read by the meshing threads. */
public record ModelDataSnapshot(Long2ObjectOpenHashMap<ModelData> data) {
    /** For the 3x3x3 sections that start at the given one. */
    public static ModelDataSnapshot of(ClientLevel level, int sectionX, int sectionY, int sectionZ) {
        Long2ObjectOpenHashMap<ModelData> found = new Long2ObjectOpenHashMap<>(0);
        ModelDataManager manager = level.getModelDataManager();
        int minY = sectionY << 4;
        int maxY = minY + 47;
        for (int x = sectionX; manager != null && x <= sectionX + 2; x++) {
            for (int z = sectionZ; z <= sectionZ + 2; z++) {
                for (Map.Entry<BlockPos, ModelData> entry : manager.getAt(new ChunkPos(x, z)).entrySet()) {
                    int y = entry.getKey().getY();
                    if (y >= minY && y <= maxY) {
                        found.put(entry.getKey().asLong(), entry.getValue());
                    }
                }
            }
        }
        return new ModelDataSnapshot(found);
    }

    public ModelData get(BlockPos pos) {
        ModelData value = data.get(pos.asLong());
        return value == null ? ModelData.EMPTY : value;
    }
}
