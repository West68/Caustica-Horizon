package dev.comfyfluffy.caustica.extvk;

import java.util.Arrays;

/**
 * Triangles in scene-local coordinates plus one packed word per triangle:
 * bits 0-23 colour (0xRRGGBB), bits 24-26 face (see {@link #FACES}), bits 28-31 light emission (0-15).
 */
public final class ExtVkMesh {
    /** Upper bound that keeps the geometry well below 100 MiB of vertex data. */
    private static final int MAX_TRIANGLES = 1_500_000;
    /** -X, +X, -Y, +Y, -Z, +Z; the shader uses the same order. */
    private static final int[][] FACES = {{-1, 0, 0}, {1, 0, 0}, {0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}};

    public final float[] positions;
    public final int[] materials;
    /** World position of the local origin. */
    public final int originX;
    public final int originY;
    public final int originZ;
    public final boolean truncated;

    private ExtVkMesh(Builder b, int originX, int originY, int originZ) {
        positions = Arrays.copyOf(b.positions, b.triangles * 9);
        materials = Arrays.copyOf(b.materials, b.triangles);
        truncated = b.truncated;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
    }

    public int triangleCount() {
        return materials.length;
    }

    /** Packs a grid cell; 0 is reserved for "empty". */
    public static int cell(int rgb, int emission) {
        int packed = (rgb & 0xFFFFFF) | Math.max(0, Math.min(15, emission)) << 28;
        return packed == 0 ? 0x010101 : packed;
    }

    /** A coloured cube standing on a floor; the cube sits on the given block position. */
    public static ExtVkMesh testScene(int originX, int originY, int originZ) {
        Builder b = new Builder();
        int[] colors = {0xE04040, 0x40C040, 0x808080, 0xF0F0F0, 0x4060E0, 0xE0C040};
        for (int face = 0; face < 6; face++) {
            b.quad(0, 1, 0, 1, 1, 1, face, colors[face]);
        }
        b.quad(-8, 0, -8, 17, 1, 17, 3, 0x707880);
        return new ExtVkMesh(b, originX, originY, originZ);
    }

    /**
     * Meshes a block grid indexed {@code x + sx * (z + sz * y)}. Faces between a filled and an empty cell are
     * emitted, merged into runs. The sides and bottom of the volume stay open; only its top gets faces, so the
     * edge of the scanned area does not look like a wall.
     */
    public static ExtVkMesh fromGrid(int[] grid, int sx, int sy, int sz, int originX, int originY, int originZ) {
        if (grid.length < sx * sy * sz) {
            throw new IllegalArgumentException("grid too small");
        }
        Builder b = new Builder();
        for (int face = 0; face < 6; face++) {
            int[] n = FACES[face];
            boolean runAlongZ = n[0] != 0; // run along an axis that lies inside the face
            int runLength = runAlongZ ? sz : sx;
            int rows = runAlongZ ? sx : sz;
            for (int y = 0; y < sy; y++) {
                for (int row = 0; row < rows; row++) {
                    int start = 0;
                    int current = 0;
                    for (int i = 0; i <= runLength; i++) {
                        int material = 0;
                        if (i < runLength) {
                            int x = runAlongZ ? row : i;
                            int z = runAlongZ ? i : row;
                            int value = grid[x + sx * (z + sz * y)];
                            if (value != 0 && exposed(grid, sx, sy, sz, x + n[0], y + n[1], z + n[2])) {
                                material = value;
                            }
                        }
                        if (material != current) {
                            if (current != 0) {
                                if (runAlongZ) {
                                    b.quad(row, y, start, 1, 1, i - start, face, current);
                                } else {
                                    b.quad(start, y, row, i - start, 1, 1, face, current);
                                }
                            }
                            current = material;
                            start = i;
                        }
                    }
                }
            }
        }
        if (b.triangles == 0) {
            // An acceleration structure needs geometry; put one invisible-sized triangle below everything.
            b.triangle(0, -64, 0, 0.001f, -64, 0, 0, -64, 0.001f, 3 << 24);
        }
        return new ExtVkMesh(b, originX, originY, originZ);
    }

    private static boolean exposed(int[] grid, int sx, int sy, int sz, int x, int y, int z) {
        if (y >= sy) {
            return true;
        }
        if (x < 0 || z < 0 || y < 0 || x >= sx || z >= sz) {
            return false;
        }
        return grid[x + sx * (z + sz * y)] == 0;
    }

    private static final class Builder {
        float[] positions = new float[9 * 4096];
        int[] materials = new int[4096];
        int triangles;
        boolean truncated;

        /** One face of the box at (x,y,z) with the given extent. */
        void quad(float x, float y, float z, float w, float h, float d, int face, int cell) {
            float x1 = x + w;
            float y1 = y + h;
            float z1 = z + d;
            int material = (cell & 0xF0FFFFFF) | face << 24;
            switch (face) {
                case 0 -> rect(x, y, z, x, y, z1, x, y1, z1, x, y1, z, material);
                case 1 -> rect(x1, y, z1, x1, y, z, x1, y1, z, x1, y1, z1, material);
                case 2 -> rect(x, y, z, x1, y, z, x1, y, z1, x, y, z1, material);
                case 3 -> rect(x, y1, z1, x1, y1, z1, x1, y1, z, x, y1, z, material);
                case 4 -> rect(x1, y, z, x, y, z, x, y1, z, x1, y1, z, material);
                default -> rect(x, y, z1, x1, y, z1, x1, y1, z1, x, y1, z1, material);
            }
        }

        private void rect(float ax, float ay, float az, float bx, float by, float bz,
                          float cx, float cy, float cz, float dx, float dy, float dz, int material) {
            triangle(ax, ay, az, bx, by, bz, cx, cy, cz, material);
            triangle(ax, ay, az, cx, cy, cz, dx, dy, dz, material);
        }

        void triangle(float ax, float ay, float az, float bx, float by, float bz, float cx, float cy, float cz,
                      int material) {
            if (triangles >= MAX_TRIANGLES) {
                truncated = true;
                return;
            }
            if (triangles == materials.length) {
                int capacity = Math.min(MAX_TRIANGLES, triangles * 2);
                materials = Arrays.copyOf(materials, capacity);
                positions = Arrays.copyOf(positions, capacity * 9);
            }
            int p = triangles * 9;
            positions[p] = ax;
            positions[p + 1] = ay;
            positions[p + 2] = az;
            positions[p + 3] = bx;
            positions[p + 4] = by;
            positions[p + 5] = bz;
            positions[p + 6] = cx;
            positions[p + 7] = cy;
            positions[p + 8] = cz;
            materials[triangles++] = material;
        }
    }
}
