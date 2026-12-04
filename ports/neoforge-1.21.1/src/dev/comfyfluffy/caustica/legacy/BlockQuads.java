package dev.comfyfluffy.caustica.legacy;

import dev.comfyfluffy.caustica.CausticaMod;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.model.data.ModelData;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Hands the faces of a block model to a consumer, in the order and with the random numbers the game uses. */
public final class BlockQuads {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final AtomicBoolean LAYOUT_REPORTED = new AtomicBoolean();

    private final Consumer<BlockQuad> consumer;
    private final BlockQuad quad = new BlockQuad();

    public BlockQuads(Consumer<BlockQuad> consumer) {
        this.consumer = consumer;
    }

    public void emit(BakedModel model, BlockAndTintGetter view, BlockPos pos, BlockState state, RandomSource random,
                     Predicate<Direction> culled) {
        long seed = state.getSeed(pos);
        ModelData data = model.getModelData(view, pos, state, view.getModelData(pos));
        random.setSeed(seed);
        for (RenderType type : model.getRenderTypes(state, random, data)) {
            ChunkSectionLayer layer = layer(type);
            for (Direction direction : DIRECTIONS) {
                if (!culled.test(direction)) {
                    random.setSeed(seed);
                    emit(model.getQuads(state, direction, random, data, type), layer, state);
                }
            }
            random.setSeed(seed);
            emit(model.getQuads(state, null, random, data, type), layer, state);
        }
    }

    private void emit(List<BakedQuad> quads, ChunkSectionLayer layer, BlockState state) {
        for (BakedQuad baked : quads) {
            if (quad.set(baked.getVertices(), baked.getTintIndex(), baked.getSprite(), layer)) {
                consumer.accept(quad);
            } else if (LAYOUT_REPORTED.compareAndSet(false, true)) {
                CausticaMod.LOGGER.warn("{} has faces with {} values instead of 32; such faces are skipped (reported once)",
                        state, baked.getVertices().length);
            }
        }
    }

    /** Tripwire is a thin line, not something that light passes through like glass. */
    static ChunkSectionLayer layer(RenderType type) {
        if (type == RenderType.solid()) {
            return ChunkSectionLayer.SOLID;
        }
        return type == RenderType.translucent() ? ChunkSectionLayer.TRANSLUCENT : ChunkSectionLayer.CUTOUT;
    }
}
