package dev.comfyfluffy.caustica.rt;

import dev.comfyfluffy.caustica.rt.accel.RtBuffer;
import dev.comfyfluffy.caustica.rt.terrain.RtTerrain;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import java.util.Arrays;
import org.lwjgl.system.MemoryUtil;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;

/** Render-thread-owned immutable generations; changes retire behind the graphics timeline. */
final class RtTorchGuidance {
    private RtTerrain owner;
    private long revision = Long.MIN_VALUE;
    private int originX, originY, originZ;
    private float[] centers = new float[0];
    private RtBuffer buffer;

    int originX() { return originX; }
    int originY() { return originY; }
    int originZ() { return originZ; }

    long update(RtContext ctx, RtTerrain terrain, double camX, double camY, double camZ) {
        int x = (int)Math.floor(camX / 16) * 16 - 32;
        int y = (int)Math.floor(camY / 16) * 16 - 32;
        int z = (int)Math.floor(camZ / 16) * 16 - 32;
        long nextRevision = terrain.staticInstanceRevision();
        float[] items = droppedLights(x, y, z);
        if (owner == terrain && revision == nextRevision && x == originX && y == originY && z == originZ
                && Arrays.equals(items, lastItems))
            return address();
        lastItems = items;
        FloatArrayList found = new FloatArrayList();
        found.addElements(0, items);
        terrain.visitTorches((tx, ty, tz, tr) -> {
            double rx = tx - x, ry = ty - y, rz = tz - z;
            double high = TorchGuidanceGrid.SIZE * TorchGuidanceGrid.CELL_SIZE + TorchGuidanceGrid.REACH;
            if (rx < -TorchGuidanceGrid.REACH || ry < -TorchGuidanceGrid.REACH || rz < -TorchGuidanceGrid.REACH
                    || rx > high || ry > high || rz > high) return;
            found.add((float)rx); found.add((float)ry); found.add((float)rz); found.add(tr);
        });
        float[] next = found.toFloatArray();
        // Chunk publications/rebases without changes to nearby torches need no grid work or upload.
        if (x != originX || y != originY || z != originZ || !Arrays.equals(centers, next)) {
            RtBuffer replacement = null;
            if (next.length != 0) {
                float[] data = TorchGuidanceGrid.build(next);
                replacement = ctx.createBuffer((long)data.length * Float.BYTES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT,
                        true, "torch continuation guidance");
                try {
                    MemoryUtil.memFloatBuffer(replacement.mapped, data.length).put(data);
                    replacement.flush();
                } catch (Throwable t) { replacement.destroy(); throw t; }
            }
            RtBuffer previous = buffer;
            buffer = replacement;
            if (previous != null) ctx.gpuExecutor().enqueueDestroyAfterGraphics(
                    ctx.gpuExecutor().latestGraphicsUseValue(), previous::destroy);
            centers = next;
            logHints(next, x, y, z, camX, camY, camZ);
        }
        originX = x; originY = y; originZ = z;
        owner = terrain; revision = nextRevision;
        return address();
    }
    private float[] lastItems = new float[0];
    /**
     * Glowing dropped items (their emissive quads are already in the path trace) as guide hints, so the guided
     * rays and their relief shadow reach them too. Positions snap to 1/4 block so bobbing items don't rebuild
     * the grid every frame; the radius covers the bob and the item's size.
     */
    private static float[] droppedLights(int ox, int oy, int oz) {
        var level = net.minecraft.client.Minecraft.getInstance().level;
        if (level == null) return new float[0];
        FloatArrayList out = new FloatArrayList();
        double high = TorchGuidanceGrid.SIZE * TorchGuidanceGrid.CELL_SIZE + TorchGuidanceGrid.REACH;
        for (var e : level.entitiesForRendering()) {
            if (!(e instanceof net.minecraft.world.entity.item.ItemEntity item) || out.size() >= 64 * 4) continue;
            double rx = item.getX() - ox, ry = item.getY() + .3 - oy, rz = item.getZ() - oz;
            if (rx < -TorchGuidanceGrid.REACH || ry < -TorchGuidanceGrid.REACH || rz < -TorchGuidanceGrid.REACH
                    || rx > high || ry > high || rz > high) continue;
            float[] emission = RtHeldLights.emission(item.getItem(), item.isUnderWater());
            if (emission[0] <= 2f) continue;
            out.add(Math.round(rx * 4) / 4f); out.add(Math.round(ry * 4) / 4f); out.add(Math.round(rz * 4) / 4f);
            out.add(.35f);
        }
        return out.toFloatArray();
    }
    private long lastLog;
    /** Torch guide hints after each rebuild (at most every 5 s): count and the head nearest the camera. */
    private void logHints(float[] c, int ox, int oy, int oz, double camX, double camY, double camZ) {
        long now = System.currentTimeMillis();
        if (now - lastLog < 5000L) return;
        lastLog = now;
        int best = -1; double bestD = Double.MAX_VALUE;
        for (int i = 0; i + 3 < c.length; i += 4) {
            double dx = ox + c[i] - camX, dy = oy + c[i + 1] - camY, dz = oz + c[i + 2] - camZ;
            double d = dx * dx + dy * dy + dz * dz;
            if (d < bestD) { bestD = d; best = i; }
        }
        if (best < 0) {
            dev.comfyfluffy.caustica.CausticaMod.LOGGER.info("RT emitter guide: 0 emitters near camera (guided rays off)");
            return;
        }
        dev.comfyfluffy.caustica.CausticaMod.LOGGER.info(String.format(java.util.Locale.ROOT,
                "RT emitter guide: %d emitters, nearest world=(%.3f, %.3f, %.3f) dist=%.2f radius=%.2f",
                c.length / 4, ox + c[best], oy + c[best + 1], oz + c[best + 2], Math.sqrt(bestD), c[best + 3]));
    }

    private long address() { return buffer == null ? 0L : buffer.deviceAddress; }

    /** Caller has drained the device (reload/device teardown), matching the other world resources. */
    void destroy() {
        if (buffer != null) buffer.destroy();
        buffer = null; owner = null; revision = Long.MIN_VALUE; centers = new float[0]; lastItems = new float[0];
    }
}
