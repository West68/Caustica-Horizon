package dev.comfyfluffy.caustica.rt;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.Arrays;

/** Pure CPU proposal grid. Hints carry no radiance; occlusion/emission remain in the real path trace. */
public final class TorchGuidanceGrid {
    public static final int SIZE = 16;
    public static final int CELL_SIZE = 4;
    // 32: a floor lit only by a light 16..32 blocks away had no hint and flashed on every chance hit. Far hints
    // get a smaller share of the rays in world.rgen (torchGuidedDiffuse), so near lighting keeps its samples.
    public static final int REACH = 32;
    private static final float REACH_SQ = REACH * REACH;
    private static final float ORE_REACH = (float) Math.sqrt(REACH_SQ * 0.5f);
    // Bounding sphere of the lit head (1/8-block cube, half-diagonal 0.108) plus slack. The old 0.65 cone was
    // ~30x the head's solid angle: almost every guided ray missed the flame, torch light stayed a rare noisy
    // event, and the denoiser averaged relief micro-shadows away with the noise.
    public static final float RADIUS = .14f;
    /** Glowing-ore hint radius (block bounding sphere). Also its tag: ores glow far less than real block lights,
     *  so they rank as if 1.4x as far and never push a nearby torch out of a cell's two slots. */
    public static final float ORE_RADIUS = .866f;
    /** Two blocks of SIZE^3 float4: [0] the nearest hint per cell (also read by world.rchit), [1] the second nearest. */
    public static final int FLOATS = SIZE * SIZE * SIZE * 8;
    public static final int SECOND = SIZE * SIZE * SIZE * 4;
    private static final int DEDUP_THRESHOLD_FLOATS = 256 * 4;
    private TorchGuidanceGrid() {}

    /** Inputs and output centers are relative to the grid origin, never large world floats. */
    public static float[] build(float[] centers) {
        if (centers.length % 4 != 0) throw new IllegalArgumentException("xyz+radius quadruples required");
        float[] grid = new float[FLOATS];
        if (centers.length == 0) return grid;
        float[] best = new float[SECOND / 4], second = new float[SECOND / 4];
        Arrays.fill(best, REACH_SQ);
        Arrays.fill(second, REACH_SQ);
        float[] splat = centers.length > DEDUP_THRESHOLD_FLOATS ? dedupForCells(centers) : centers;
        for (int i = 0; i < splat.length; i += 4) {
            float x = splat[i], y = splat[i + 1], z = splat[i + 2];
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) continue;
            boolean isOre = splat[i + 3] == ORE_RADIUS;
            float reach = isOre ? ORE_REACH : REACH;
            float maxRawD2 = isOre ? REACH_SQ * 0.5f : REACH_SQ;
            int x0 = lower(x, reach), x1 = upper(x, reach);
            int y0 = lower(y, reach), y1 = upper(y, reach);
            int z0 = lower(z, reach), z1 = upper(z, reach);
            float r = splat[i + 3] > 0 ? splat[i + 3] : RADIUS;
            for (int iz = z0; iz <= z1; iz++) {
                float dz = (iz + .5f) * CELL_SIZE - z;
                float dz2 = dz * dz;
                if (dz2 >= maxRawD2) continue;
                int zBase = iz * SIZE;
                for (int iy = y0; iy <= y1; iy++) {
                    float dy = (iy + .5f) * CELL_SIZE - y;
                    float dyz2 = dy * dy + dz2;
                    if (dyz2 >= maxRawD2) continue;
                    int zyBase = (zBase + iy) * SIZE;
                    for (int ix = x0; ix <= x1; ix++) {
                        float dx = (ix + .5f) * CELL_SIZE - x;
                        float d2 = dx * dx + dyz2;
                        if (isOre) d2 *= 2f;
                        int cell = zyBase + ix;
                        int offset = cell * 4;
                        if (d2 < best[cell]) {
                            // The old nearest becomes the second: emitters packed together all get aimed at.
                            if (grid[offset + 3] > 0) {
                                System.arraycopy(grid, offset, grid, SECOND + offset, 4);
                                second[cell] = best[cell];
                            }
                            best[cell] = d2;
                            grid[offset] = x; grid[offset + 1] = y; grid[offset + 2] = z; grid[offset + 3] = r;
                        } else if (d2 < second[cell]) {
                            second[cell] = d2;
                            grid[SECOND + offset] = x; grid[SECOND + offset + 1] = y; grid[SECOND + offset + 2] = z;
                            grid[SECOND + offset + 3] = r;
                        }
                    }
                }
            }
        }
        clusters(centers, grid);
        return grid;
    }

    /**
     * When thousands of emitters (mostly glowing ores) sit in the search box, pre-reduce each 4x4x4 cell
     * to at most 2 non-ore emitters (or 1 non-ore + 1 ore, or 1 ore) before splatting into the 16^3 grid.
     */
    private static float[] dedupForCells(float[] centers) {
        int estCells = Math.min(4096, Math.max(64, centers.length >> 3));
        Int2IntOpenHashMap cellMap = new Int2IntOpenHashMap(estCells);
        cellMap.defaultReturnValue(-1);
        int cap = Math.max(64, estCells);
        int cellCount = 0;
        int[] n0Idx = new int[cap], n1Idx = new int[cap], oreIdx = new int[cap];
        float[] n0D2 = new float[cap], n1D2 = new float[cap], oreD2 = new float[cap];
        float invCell = 1f / CELL_SIZE;
        for (int i = 0; i < centers.length; i += 4) {
            float x = centers[i], y = centers[i + 1], z = centers[i + 2];
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) continue;
            int cx = (int) Math.floor(x * invCell);
            int cy = (int) Math.floor(y * invCell);
            int cz = (int) Math.floor(z * invCell);
            if (cx < -8 || cx > 23 || cy < -8 || cy > 23 || cz < -8 || cz > 23) continue;
            int key = ((cx + 8) << 10) | ((cy + 8) << 5) | (cz + 8);
            int slot = cellMap.get(key);
            if (slot < 0) {
                slot = cellCount++;
                if (slot == cap) {
                    int newCap = cap << 1;
                    n0Idx = Arrays.copyOf(n0Idx, newCap);
                    n1Idx = Arrays.copyOf(n1Idx, newCap);
                    oreIdx = Arrays.copyOf(oreIdx, newCap);
                    n0D2 = Arrays.copyOf(n0D2, newCap);
                    n1D2 = Arrays.copyOf(n1D2, newCap);
                    oreD2 = Arrays.copyOf(oreD2, newCap);
                    cap = newCap;
                }
                cellMap.put(key, slot);
                n0Idx[slot] = -1;
                n1Idx[slot] = -1;
                oreIdx[slot] = -1;
                n0D2[slot] = Float.MAX_VALUE;
                n1D2[slot] = Float.MAX_VALUE;
                oreD2[slot] = Float.MAX_VALUE;
            }
            float dx = (cx + .5f) * CELL_SIZE - x;
            float dy = (cy + .5f) * CELL_SIZE - y;
            float dz = (cz + .5f) * CELL_SIZE - z;
            float d2 = dx * dx + dy * dy + dz * dz;
            if (centers[i + 3] == ORE_RADIUS) {
                if (d2 < oreD2[slot]) {
                    oreD2[slot] = d2;
                    oreIdx[slot] = i;
                }
            } else if (d2 < n0D2[slot]) {
                n1D2[slot] = n0D2[slot];
                n1Idx[slot] = n0Idx[slot];
                n0D2[slot] = d2;
                n0Idx[slot] = i;
            } else if (d2 < n1D2[slot]) {
                n1D2[slot] = d2;
                n1Idx[slot] = i;
            }
        }
        int outCount = 0;
        for (int s = 0; s < cellCount; s++) {
            if (n0Idx[s] >= 0) outCount++;
            if (n1Idx[s] >= 0) outCount++;
            if (n1Idx[s] < 0 && oreIdx[s] >= 0) outCount++;
        }
        float[] out = new float[outCount * 4];
        int w = 0;
        for (int s = 0; s < cellCount; s++) {
            int i0 = n0Idx[s];
            if (i0 >= 0) {
                System.arraycopy(centers, i0, out, w, 4);
                w += 4;
            }
            int i1 = n1Idx[s];
            if (i1 >= 0) {
                System.arraycopy(centers, i1, out, w, 4);
                w += 4;
            } else {
                int io = oreIdx[s];
                if (io >= 0) {
                    System.arraycopy(centers, io, out, w, 4);
                    w += 4;
                }
            }
        }
        return out;
    }

    /** Cluster bin edge in blocks. */
    static final int BIN = 8;

    /**
     * A pile of lights (dozens of emitters on one build) left all but two to chance hits, and each flashed. Lights
     * sharing an 8-block bin become one bounding sphere, and a cell's second slot aims at the nearest such pile:
     * a ray that lands on any of its lights is then a guided one. Ores are dim and stay out of the piles.
     */
    private static void clusters(float[] c, float[] grid) {
        Long2IntOpenHashMap binMap = new Long2IntOpenHashMap(64);
        binMap.defaultReturnValue(-1);
        int cap = 64, binCount = 0;
        double[] sumX = new double[cap], sumY = new double[cap], sumZ = new double[cap];
        int[] count = new int[cap];
        for (int i = 0; i < c.length; i += 4) {
            if (c[i + 3] == ORE_RADIUS || !Float.isFinite(c[i]) || !Float.isFinite(c[i + 1]) || !Float.isFinite(c[i + 2])) continue;
            long key = binKey(c[i], c[i + 1], c[i + 2]);
            int idx = binMap.get(key);
            if (idx < 0) {
                idx = binCount++;
                if (idx == cap) {
                    int newCap = cap << 1;
                    sumX = Arrays.copyOf(sumX, newCap);
                    sumY = Arrays.copyOf(sumY, newCap);
                    sumZ = Arrays.copyOf(sumZ, newCap);
                    count = Arrays.copyOf(count, newCap);
                    cap = newCap;
                }
                binMap.put(key, idx);
            }
            sumX[idx] += c[i]; sumY[idx] += c[i + 1]; sumZ[idx] += c[i + 2]; count[idx]++;
        }
        if (binCount == 0) return;
        float[] maxRadius = new float[binCount];
        boolean anyMulti = false;
        for (int i = 0; i < c.length; i += 4) {
            if (c[i + 3] == ORE_RADIUS || !Float.isFinite(c[i]) || !Float.isFinite(c[i + 1]) || !Float.isFinite(c[i + 2])) continue;
            int idx = binMap.get(binKey(c[i], c[i + 1], c[i + 2]));
            int cnt = count[idx];
            if (cnt < 2) continue;
            anyMulti = true;
            double dx = c[i] - sumX[idx] / cnt, dy = c[i + 1] - sumY[idx] / cnt, dz = c[i + 2] - sumZ[idx] / cnt;
            float r = (float) Math.sqrt(dx * dx + dy * dy + dz * dz) + (c[i + 3] > 0 ? c[i + 3] : RADIUS);
            if (r > maxRadius[idx]) maxRadius[idx] = r;
        }
        if (!anyMulti) return;
        float[] best = new float[SECOND / 4];
        Arrays.fill(best, REACH_SQ);
        for (int idx = 0; idx < binCount; idx++) {
            int cnt = count[idx];
            if (cnt < 2) continue;
            float x = (float) (sumX[idx] / cnt), y = (float) (sumY[idx] / cnt), z = (float) (sumZ[idx] / cnt);
            float r = maxRadius[idx];
            int x0 = lower(x, REACH), x1 = upper(x, REACH);
            int y0 = lower(y, REACH), y1 = upper(y, REACH);
            int z0 = lower(z, REACH), z1 = upper(z, REACH);
            for (int iz = z0; iz <= z1; iz++) {
                float dz = (iz + .5f) * CELL_SIZE - z;
                float dz2 = dz * dz;
                if (dz2 >= REACH_SQ) continue;
                int zBase = iz * SIZE;
                for (int iy = y0; iy <= y1; iy++) {
                    float dy = (iy + .5f) * CELL_SIZE - y;
                    float dyz2 = dy * dy + dz2;
                    if (dyz2 >= REACH_SQ) continue;
                    int zyBase = (zBase + iy) * SIZE;
                    for (int ix = x0; ix <= x1; ix++) {
                        float dx = (ix + .5f) * CELL_SIZE - x;
                        float d2 = dx * dx + dyz2;
                        int cell = zyBase + ix;
                        if (d2 >= best[cell]) continue;
                        best[cell] = d2;
                        int offset = SECOND + cell * 4;
                        grid[offset] = x; grid[offset + 1] = y; grid[offset + 2] = z; grid[offset + 3] = r;
                    }
                }
            }
        }
    }
    private static long binKey(float x, float y, float z) {
        long bx = (long) Math.floor(x / BIN) & 0x1FFFFF, by = (long) Math.floor(y / BIN) & 0x1FFFFF, bz = (long) Math.floor(z / BIN) & 0x1FFFFF;
        return bx << 42 | by << 21 | bz;
    }
    private static int lower(float p, float reach) { return Math.max(0, (int)Math.ceil((p - reach) / CELL_SIZE - .5)); }
    private static int upper(float p, float reach) { return Math.min(SIZE - 1, (int)Math.floor((p + reach) / CELL_SIZE - .5)); }
}
