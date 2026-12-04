package dev.comfyfluffy.caustica.legacy;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

/**
 * Rain and snow columns around the camera, as the game of these versions lays them out in its own weather pass
 * (same radius, column heights, sheet directions, scrolling and fade). Newer versions hand the renderer a list of
 * columns; here they are produced directly as quads, relative to the camera.
 */
public final class LegacyWeather {
    public static final ResourceLocation RAIN = ResourceLocation.withDefaultNamespace("textures/environment/rain.png");
    public static final ResourceLocation SNOW = ResourceLocation.withDefaultNamespace("textures/environment/snow.png");
    /** Rain and snow in the ray traced picture; the loader's settings switch it, effective at once. */
    public static volatile boolean enabled = true;
    private static final float[] SIZE_X = new float[1024];
    private static final float[] SIZE_Z = new float[1024];

    static {
        for (int i = 0; i < 32; i++) {
            for (int j = 0; j < 32; j++) {
                float dx = j - 16;
                float dz = i - 16;
                float length = Mth.sqrt(dx * dx + dz * dz);
                SIZE_X[i << 5 | j] = length == 0f ? 1f : -dz / length;
                SIZE_Z[i << 5 | j] = length == 0f ? 0f : dx / length;
            }
        }
    }

    public interface Sink {
        void vertex(float x, float y, float z, float u, float v, int argb, int light);
    }

    private LegacyWeather() {
    }

    /** The rain (snow false) or snow columns of this frame. */
    public static void columns(Minecraft mc, float partial, Vec3 cam, boolean snow, Sink out) {
        ClientLevel level = mc.level;
        if (level == null || !enabled) {
            return;
        }
        float strength = level.getRainLevel(partial);
        if (strength <= 0f) {
            return;
        }
        int cx = Mth.floor(cam.x);
        int cy = Mth.floor(cam.y);
        int cz = Mth.floor(cam.z);
        int radius = Minecraft.useFancyGraphics() ? 10 : 5;
        int ticks = (int) level.getGameTime();
        float time = ticks + partial;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = cz - radius; z <= cz + radius; z++) {
            for (int x = cx - radius; x <= cx + radius; x++) {
                int index = (z - cz + 16) * 32 + x - cx + 16;
                double halfX = SIZE_X[index] * 0.5;
                double halfZ = SIZE_Z[index] * 0.5;
                pos.set(x, cy, z);
                Biome biome = level.getBiome(pos).value();
                if (!biome.hasPrecipitation()) {
                    continue;
                }
                int ground = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z);
                int bottom = Math.max(cy - radius, ground);
                int top = Math.max(cy + radius, ground);
                int lightY = Math.max(ground, cy);
                if (bottom == top) {
                    continue;
                }
                RandomSource random = RandomSource.create((long) x * x * 3121 + x * 45238971L ^ (long) z * z * 418711 + z * 13761L);
                pos.set(x, bottom, z);
                Biome.Precipitation precipitation = biome.getPrecipitationAt(pos);
                double dx = x + 0.5 - cam.x;
                double dz = z + 0.5 - cam.z;
                float distance = (float) Math.sqrt(dx * dx + dz * dz) / radius;
                pos.set(x, lightY, z);
                int light = LevelRenderer.getLightColor(level, pos);
                float u0;
                float v0;
                float v1;
                float alpha;
                if (precipitation == Biome.Precipitation.RAIN && !snow) {
                    int phase = ticks + x * x * 3121 + x * 45238971 + z * z * 418711 + z * 13761 & 31;
                    float scroll = -(phase + partial) / 32.0f * (3.0f + random.nextFloat());
                    u0 = 0f;
                    v0 = bottom * 0.25f + scroll;
                    v1 = top * 0.25f + scroll;
                    alpha = ((1.0f - distance * distance) * 0.5f + 0.5f) * strength;
                } else if (precipitation == Biome.Precipitation.SNOW && snow) {
                    float scroll = -((ticks & 511) + partial) / 512.0f;
                    float driftU = (float) (random.nextDouble() + time * 0.01 * (float) random.nextGaussian());
                    float driftV = (float) (random.nextDouble() + time * (float) random.nextGaussian() * 0.001);
                    u0 = driftU;
                    v0 = bottom * 0.25f + scroll + driftV;
                    v1 = top * 0.25f + scroll + driftV;
                    alpha = ((1.0f - distance * distance) * 0.3f + 0.5f) * strength;
                    int sky = light >> 16 & 65535;
                    int block = light & 65535;
                    light = (sky * 3 + 240) / 4 << 16 | (block * 3 + 240) / 4;
                } else {
                    continue;
                }
                int color = Mth.clamp((int) (alpha * 255f), 0, 255) << 24 | 0xFFFFFF;
                float x0 = (float) (x - cam.x - halfX + 0.5);
                float x1 = (float) (x - cam.x + halfX + 0.5);
                float z0 = (float) (z - cam.z - halfZ + 0.5);
                float z1 = (float) (z - cam.z + halfZ + 0.5);
                float yTop = (float) (top - cam.y);
                float yBottom = (float) (bottom - cam.y);
                out.vertex(x0, yTop, z0, u0, v0, color, light);
                out.vertex(x1, yTop, z1, u0 + 1f, v0, color, light);
                out.vertex(x1, yBottom, z1, u0 + 1f, v1, color, light);
                out.vertex(x0, yBottom, z0, u0, v1, color, light);
            }
        }
    }
}
