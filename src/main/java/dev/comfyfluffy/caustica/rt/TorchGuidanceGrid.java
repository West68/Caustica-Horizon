package dev.comfyfluffy.caustica.rt;

import java.util.Arrays;

/** Pure CPU proposal grid. Hints carry no radiance; occlusion/emission remain in the real path trace. */
public final class TorchGuidanceGrid {
    public static final int SIZE = 16;
    public static final int CELL_SIZE = 4;
    // 32: a floor lit only by a light 16..32 blocks away had no hint and flashed on every chance hit. Far hints
    // get a smaller share of the rays in world.rgen (torchGuidedDiffuse), so near lighting keeps its samples.
    public static final int REACH = 32;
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
    private TorchGuidanceGrid() {}

    /** Inputs and output centers are relative to the grid origin, never large world floats. */
    public static float[] build(float[] centers) {
        if (centers.length % 4 != 0) throw new IllegalArgumentException("xyz+radius quadruples required");
        float[] grid = new float[FLOATS];
        float[] best = new float[SECOND / 4], second = new float[SECOND / 4];
        Arrays.fill(best, REACH * REACH);
        Arrays.fill(second, REACH * REACH);
        for (int i = 0; i < centers.length; i += 4) {
            float x = centers[i], y = centers[i + 1], z = centers[i + 2];
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) continue;
            int x0 = lower(x), x1 = upper(x), y0 = lower(y), y1 = upper(y), z0 = lower(z), z1 = upper(z);
            for (int iz = z0; iz <= z1; iz++) for (int iy = y0; iy <= y1; iy++) for (int ix = x0; ix <= x1; ix++) {
                float dx = (ix + .5f) * CELL_SIZE - x, dy = (iy + .5f) * CELL_SIZE - y,
                        dz = (iz + .5f) * CELL_SIZE - z;
                float d2 = dx * dx + dy * dy + dz * dz;
                if (centers[i + 3] == ORE_RADIUS) d2 *= 2f;
                int cell = (iz * SIZE + iy) * SIZE + ix;
                float r = centers[i + 3] > 0 ? centers[i + 3] : RADIUS;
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
        clusters(centers, grid);
        return grid;
    }

    /** Cluster bin edge in blocks. */
    static final int BIN = 8;

    /**
     * A pile of lights (dozens of emitters on one build) left all but two to chance hits, and each flashed. Lights
     * sharing an 8-block bin become one bounding sphere, and a cell's second slot aims at the nearest such pile:
     * a ray that lands on any of its lights is then a guided one. Ores are dim and stay out of the piles.
     */
    private static void clusters(float[] c, float[] grid) {
        java.util.HashMap<Long, double[]> bins = new java.util.HashMap<>(); // sum x,y,z, count
        for (int i = 0; i < c.length; i += 4) {
            if (c[i + 3] == ORE_RADIUS || !Float.isFinite(c[i]) || !Float.isFinite(c[i + 1]) || !Float.isFinite(c[i + 2])) continue;
            double[] b = bins.computeIfAbsent(binKey(c[i], c[i + 1], c[i + 2]), k -> new double[4]);
            b[0] += c[i]; b[1] += c[i + 1]; b[2] += c[i + 2]; b[3]++;
        }
        java.util.HashMap<Long, Float> radius = new java.util.HashMap<>();
        for (int i = 0; i < c.length; i += 4) {
            if (c[i + 3] == ORE_RADIUS || !Float.isFinite(c[i]) || !Float.isFinite(c[i + 1]) || !Float.isFinite(c[i + 2])) continue;
            long key = binKey(c[i], c[i + 1], c[i + 2]);
            double[] b = bins.get(key);
            if (b[3] < 2) continue;
            double dx = c[i] - b[0] / b[3], dy = c[i + 1] - b[1] / b[3], dz = c[i + 2] - b[2] / b[3];
            float r = (float) Math.sqrt(dx * dx + dy * dy + dz * dz) + (c[i + 3] > 0 ? c[i + 3] : RADIUS);
            radius.merge(key, r, Math::max);
        }
        float[] best = new float[SECOND / 4];
        Arrays.fill(best, REACH * REACH);
        for (var e : radius.entrySet()) {
            double[] b = bins.get(e.getKey());
            float x = (float) (b[0] / b[3]), y = (float) (b[1] / b[3]), z = (float) (b[2] / b[3]), r = e.getValue();
            int x0 = lower(x), x1 = upper(x), y0 = lower(y), y1 = upper(y), z0 = lower(z), z1 = upper(z);
            for (int iz = z0; iz <= z1; iz++) for (int iy = y0; iy <= y1; iy++) for (int ix = x0; ix <= x1; ix++) {
                float dx = (ix + .5f) * CELL_SIZE - x, dy = (iy + .5f) * CELL_SIZE - y, dz = (iz + .5f) * CELL_SIZE - z;
                float d2 = dx * dx + dy * dy + dz * dz;
                int cell = (iz * SIZE + iy) * SIZE + ix;
                if (d2 >= best[cell]) continue;
                best[cell] = d2;
                int offset = SECOND + cell * 4;
                grid[offset] = x; grid[offset + 1] = y; grid[offset + 2] = z; grid[offset + 3] = r;
            }
        }
    }
    private static long binKey(float x, float y, float z) {
        long bx = (long) Math.floor(x / BIN) & 0x1FFFFF, by = (long) Math.floor(y / BIN) & 0x1FFFFF, bz = (long) Math.floor(z / BIN) & 0x1FFFFF;
        return bx << 42 | by << 21 | bz;
    }
    private static int lower(float p) { return Math.max(0, (int)Math.ceil((p - REACH) / CELL_SIZE - .5)); }
    private static int upper(float p) { return Math.min(SIZE - 1, (int)Math.floor((p + REACH) / CELL_SIZE - .5)); }
}
