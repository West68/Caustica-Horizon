package dev.comfyfluffy.caustica.rt;

import dev.comfyfluffy.caustica.rt.accel.RtBuffer;
import dev.comfyfluffy.caustica.rt.terrain.RtTerrain;
import dev.comfyfluffy.caustica.rt.terrain.RtWorkerPool;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import java.util.Arrays;
import org.lwjgl.system.MemoryUtil;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;

/**
 * Render-thread-owned triple-buffered torch continuation guidance; heavy grid construction runs
 * asynchronously on {@link RtWorkerPool} and throttles terrain-revision churn.
 */
final class RtTorchGuidance {
    private static final int RING = 3;
    private static final long REBUILD_INTERVAL_NANOS = 250_000_000L;

    private record PendingResult(long generation, int ox, int oy, int oz,
                                 float[] data, float[] centers, double camX, double camY, double camZ) {}

    private RtTerrain owner;
    private long revision = Long.MIN_VALUE;
    private long generation;
    private long lastCheckNanos;
    private int publishedOriginX, publishedOriginY, publishedOriginZ;
    private int requestedOriginX, requestedOriginY, requestedOriginZ;
    private boolean hasRequested;
    private boolean buildInFlight;
    private volatile PendingResult completed;

    private float[] centers = new float[0];
    private float[] lastItems = new float[0];
    private final FloatArrayList foundScratch = new FloatArrayList();
    private final FloatArrayList droppedScratch = new FloatArrayList();

    private final RtBuffer[] ring = new RtBuffer[RING];
    private final long[] ringLastUse = new long[RING];
    private int activeSlot = -1;
    private boolean hasData;

    int originX() { return publishedOriginX; }
    int originY() { return publishedOriginY; }
    int originZ() { return publishedOriginZ; }

    long update(RtContext ctx, RtTerrain terrain, double camX, double camY, double camZ) {
        if (owner != terrain) {
            owner = terrain;
            revision = Long.MIN_VALUE;
            lastItems = new float[0];
            centers = new float[0];
            lastCheckNanos = 0L;
            hasRequested = false;
            hasData = false;
            buildInFlight = false;
            completed = null;
            generation++;
        }

        PendingResult ready = completed;
        if (ready != null) {
            if (ready.generation != generation) {
                completed = null;
                buildInFlight = false;
            } else if (ready.data == null) {
                hasData = false;
                publishedOriginX = ready.ox;
                publishedOriginY = ready.oy;
                publishedOriginZ = ready.oz;
                completed = null;
                buildInFlight = false;
                logHints(ready.centers, ready.ox, ready.oy, ready.oz, ready.camX, ready.camY, ready.camZ);
            } else {
                int nextSlot = (activeSlot + 1) % RING;
                if (ring[nextSlot] == null || ctx.gpuExecutor().completedGraphicsValue() >= ringLastUse[nextSlot]) {
                    if (ring[nextSlot] == null) {
                        ring[nextSlot] = ctx.createBuffer((long) TorchGuidanceGrid.FLOATS * Float.BYTES,
                                VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true, "torch continuation guidance");
                    }
                    MemoryUtil.memFloatBuffer(ring[nextSlot].mapped, ready.data.length).put(ready.data);
                    ring[nextSlot].flush(0L, (long) ready.data.length * Float.BYTES);
                    activeSlot = nextSlot;
                    hasData = true;
                    publishedOriginX = ready.ox;
                    publishedOriginY = ready.oy;
                    publishedOriginZ = ready.oz;
                    completed = null;
                    buildInFlight = false;
                    logHints(ready.centers, ready.ox, ready.oy, ready.oz, ready.camX, ready.camY, ready.camZ);
                }
            }
        }

        if (!buildInFlight && completed == null) {
            int x = (int) Math.floor(camX / 16) * 16 - 32;
            int y = (int) Math.floor(camY / 16) * 16 - 32;
            int z = (int) Math.floor(camZ / 16) * 16 - 32;
            long nextRevision = terrain.staticInstanceRevision();
            boolean originMoved = !hasRequested || x != requestedOriginX || y != requestedOriginY || z != requestedOriginZ;
            long now = System.nanoTime();
            boolean intervalReady = lastCheckNanos == 0L || now - lastCheckNanos >= REBUILD_INTERVAL_NANOS;

            if (originMoved || intervalReady) {
                float[] items = droppedLights(x, y, z);
                if (!originMoved && revision == nextRevision && Arrays.equals(items, lastItems)) {
                    lastCheckNanos = now;
                } else {
                    lastCheckNanos = now;
                    lastItems = items;
                    revision = nextRevision;
                    requestedOriginX = x;
                    requestedOriginY = y;
                    requestedOriginZ = z;
                    hasRequested = true;

                    foundScratch.clear();
                    foundScratch.addElements(0, items);
                    double high = TorchGuidanceGrid.SIZE * TorchGuidanceGrid.CELL_SIZE + TorchGuidanceGrid.REACH;
                    terrain.visitTorches((tx, ty, tz, tr) -> {
                        double rx = tx - x, ry = ty - y, rz = tz - z;
                        if (rx < -TorchGuidanceGrid.REACH || ry < -TorchGuidanceGrid.REACH || rz < -TorchGuidanceGrid.REACH
                                || rx > high || ry > high || rz > high) return;
                        foundScratch.add((float) rx);
                        foundScratch.add((float) ry);
                        foundScratch.add((float) rz);
                        foundScratch.add(tr);
                    });
                    float[] next = foundScratch.toFloatArray();
                    if (originMoved || !Arrays.equals(centers, next)) {
                        centers = next;
                        if (next.length == 0) {
                            hasData = false;
                            publishedOriginX = x;
                            publishedOriginY = y;
                            publishedOriginZ = z;
                            logHints(next, x, y, z, camX, camY, camZ);
                        } else {
                            final long gen = generation;
                            final int ox = x, oy = y, oz = z;
                            final float[] snapshot = next;
                            final double cx = camX, cy = camY, cz = camZ;
                            buildInFlight = true;
                            try {
                                RtWorkerPool.INSTANCE.submit(() -> {
                                    if (gen != generation) return;
                                    try {
                                        float[] data = TorchGuidanceGrid.build(snapshot);
                                        completed = new PendingResult(gen, ox, oy, oz, data, snapshot, cx, cy, cz);
                                    } catch (Throwable t) {
                                        completed = new PendingResult(gen, ox, oy, oz, null, new float[0], cx, cy, cz);
                                        dev.comfyfluffy.caustica.CausticaMod.LOGGER.warn("RT torch guidance build failed", t);
                                    }
                                });
                            } catch (Throwable submitFailure) {
                                buildInFlight = false;
                                throw submitFailure;
                            }
                        }
                    }
                }
            }
        }

        if (hasData && activeSlot >= 0 && ring[activeSlot] != null) {
            ringLastUse[activeSlot] = ctx.gpuExecutor().latestGraphicsUseValue() + 1L;
            return ring[activeSlot].deviceAddress;
        }
        return 0L;
    }

    /**
     * Glowing dropped items (their emissive quads are already in the path trace) as guide hints, so the guided
     * rays and their relief shadow reach them too. Positions snap to 1/4 block so bobbing items don't rebuild
     * the grid every frame; the radius covers the bob and the item's size.
     */
    private float[] droppedLights(int ox, int oy, int oz) {
        var level = net.minecraft.client.Minecraft.getInstance().level;
        if (level == null) return new float[0];
        droppedScratch.clear();
        double high = TorchGuidanceGrid.SIZE * TorchGuidanceGrid.CELL_SIZE + TorchGuidanceGrid.REACH;
        for (var e : level.entitiesForRendering()) {
            if (!(e instanceof net.minecraft.world.entity.item.ItemEntity item) || droppedScratch.size() >= 64 * 4) continue;
            double rx = item.getX() - ox, ry = item.getY() + .3 - oy, rz = item.getZ() - oz;
            if (rx < -TorchGuidanceGrid.REACH || ry < -TorchGuidanceGrid.REACH || rz < -TorchGuidanceGrid.REACH
                    || rx > high || ry > high || rz > high) continue;
            float[] emission = RtHeldLights.emission(item.getItem(), item.isUnderWater());
            if (emission[0] <= 2f) continue;
            droppedScratch.add(Math.round(rx * 4) / 4f);
            droppedScratch.add(Math.round(ry * 4) / 4f);
            droppedScratch.add(Math.round(rz * 4) / 4f);
            droppedScratch.add(.35f);
        }
        return droppedScratch.isEmpty() ? EMPTY_FLOATS : droppedScratch.toFloatArray();
    }

    private static final float[] EMPTY_FLOATS = new float[0];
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

    /** Caller has drained the device (reload/device teardown), matching the other world resources. */
    void destroy() {
        generation++;
        completed = null;
        buildInFlight = false;
        hasRequested = false;
        hasData = false;
        activeSlot = -1;
        lastCheckNanos = 0L;
        for (int i = 0; i < RING; i++) {
            if (ring[i] != null) {
                ring[i].destroy();
                ring[i] = null;
            }
            ringLastUse[i] = 0L;
        }
        owner = null;
        revision = Long.MIN_VALUE;
        centers = new float[0];
        lastItems = new float[0];
    }
}
