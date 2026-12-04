package dev.comfyfluffy.caustica.rt.entity;

import com.mojang.blaze3d.platform.NativeImage;
import dev.comfyfluffy.caustica.CausticaConfig;
import dev.comfyfluffy.caustica.CausticaMod;
import dev.comfyfluffy.caustica.legacy.GpuTextureView;
import dev.comfyfluffy.caustica.legacy.LegacyTextures;
import dev.comfyfluffy.caustica.legacy.RenderTypeInfo;
import dev.comfyfluffy.caustica.rt.RtComposite;
import dev.comfyfluffy.caustica.rt.host.RtHosts;
import dev.comfyfluffy.caustica.rt.material.PortalMaterials;
import dev.comfyfluffy.caustica.rt.material.RtMaterialRegistry;
import dev.comfyfluffy.caustica.rt.material.RtMaterials;
import dev.comfyfluffy.caustica.rt.pipeline.RtPipeline;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Textures and materials of everything that is not terrain. Slot 0 is the block atlas. A slot whose texture has
 * gone is only used again after all frames that could still read it. Render thread only.
 */
public final class RtEntityTextures {
    public static final RtEntityTextures INSTANCE = new RtEntityTextures();
    private static final ResourceLocation WHITE = ResourceLocation.fromNamespaceAndPath("caustica", "rt_white");
    /** Asking OpenGL about a texture is slow, so a known one is only looked at again after this many frames. */
    private static final long RECHECK_FRAMES = 120;
    private static final long REUSE_FRAMES = 8;

    private record Pending(int slot, long view) {
    }

    private static final class Entry {
        GpuTextureView texture;
        int slot;
        long checked;
    }

    private record Retired(int slot, long frame) {
    }

    private final Map<ResourceLocation, Entry> entries = new HashMap<>();
    private final ArrayDeque<Retired> retired = new ArrayDeque<>();
    private final List<Pending> pending = new ArrayList<>();
    private int capacity = maxTextures();
    private int next = 1;
    private boolean fullReported;
    private boolean whiteRegistered;

    private RtEntityTextures() {
    }

    public static int maxTextures() {
        return Math.max(CausticaConfig.Rt.EntityTextures.MAX_TEXTURES.value(), 4096);
    }

    public static int descriptorCapacity() {
        return maxTextures();
    }

    static boolean entityPbr() {
        return CausticaConfig.Rt.EntityTextures.PBR.value();
    }

    int slotFor(RenderTypeInfo type) {
        return type.texture() == null ? whiteSlot() : slotFor(type.texture());
    }

    /** White when the texture cannot be used; the block atlas would show unrelated blocks. */
    public int slotFor(ResourceLocation location) {
        if (TextureAtlas.LOCATION_BLOCKS.equals(location)) {
            return 0;
        }
        int slot = find(location);
        return slot == 0 ? whiteSlot() : slot;
    }

    int whiteSlot() {
        if (!whiteRegistered) {
            whiteRegistered = true;
            NativeImage image = new NativeImage(1, 1, false);
            image.setPixelRGBA(0, 0, 0xFFFFFFFF);
            Minecraft.getInstance().getTextureManager().register(WHITE, new DynamicTexture(image));
        }
        return find(WHITE);
    }

    private int find(ResourceLocation location) {
        long frame = RtComposite.frameCounter();
        Entry entry = entries.get(location);
        if (entry != null && frame - entry.checked < RECHECK_FRAMES && !entry.texture.texture().isClosed()) {
            return entry.slot;
        }
        GpuTextureView texture = LegacyTextures.view(location);
        long view = RtHosts.imageView(texture);
        if (entry != null) {
            if (view != 0L && entry.texture == texture) {
                entry.checked = frame;
                return entry.slot;
            }
            entries.remove(location);
            retired.addLast(new Retired(entry.slot, frame));
        }
        if (view == 0L) {
            return 0;
        }
        int slot;
        Retired old = retired.peekFirst();
        if (old != null && frame - old.frame >= REUSE_FRAMES) {
            slot = retired.removeFirst().slot;
        } else if (next < Math.min(capacity, maxTextures())) {
            slot = next++;
        } else {
            if (!fullReported) {
                fullReported = true;
                CausticaMod.LOGGER.warn("Entity texture array is full ({} slots)", capacity);
            }
            return 0;
        }
        entry = new Entry();
        entry.texture = texture;
        entry.slot = slot;
        entry.checked = frame;
        entries.put(location, entry);
        pending.add(new Pending(slot, view));
        return slot;
    }

    /** The same rules as in the newer versions, with this version's render type names. */
    int materialFor(RenderTypeInfo type) {
        RtMaterialRegistry registry = RtMaterialRegistry.INSTANCE;
        String texture = type.texture() == null ? "" : type.texture().toString();
        String name = type.name();
        boolean atlas = texture.contains("textures/atlas/");
        int id = type.texture() != null && !atlas && (entityPbr() || PortalMaterials.flags(texture) != 0)
                ? registry.resolveEntityTexture(type.texture(), type.blends()) : registry.entityFallbackId(type.blends());
        boolean brightOnly = texture.contains("/blaze") || texture.contains("magmacube") || texture.contains("magma_cube");
        boolean additive = name.contains("eyes") || name.contains("energy_swirl");
        boolean crystal = texture.contains("end_crystal") && !texture.contains("beam");
        boolean bright = texture.contains("/allay/") || texture.contains("/illager/vex") || texture.contains("dragon_fireball")
                || texture.contains("shulker/spark") || texture.contains("experience_orb") || texture.contains("end_crystal_beam")
                || texture.contains("/conduit/") || name.contains("beacon_beam") || name.contains("lightning")
                || name.contains("emissive") || name.contains("dragon_rays") || texture.contains("dragon_exploding")
                || texture.contains("glow_squid");
        if (CausticaConfig.Rt.Visuals.VANILLA_ENTITY_EMISSION.value() && (crystal || bright || brightOnly || additive)) {
            return registry.withEntityEmission(id, brightOnly, additive, crystal);
        }
        return additive ? registry.withAdditiveEntityAlpha(id) : id;
    }

    int spriteMaterial(TextureAtlasSprite sprite, boolean blends) {
        RtMaterialRegistry registry = RtMaterialRegistry.INSTANCE;
        boolean glass = RtMaterials.refractiveSprite(sprite.contents().name().toString(), false);
        int id = registry.requireSnapshot().resolve(sprite, RtMaterials.Profile.DEFAULT, glass, false);
        return blends && !glass ? registry.withStochasticAlpha(id) : id;
    }

    public void uploadPending(RtPipeline pipeline, long sampler) {
        for (Pending p : pending) {
            pipeline.setEntityAlbedoTexture(p.slot(), p.view(), sampler);
        }
        pending.clear();
    }

    public void reset(int descriptorCapacity) {
        capacity = Math.max(1, descriptorCapacity);
        entries.clear();
        retired.clear();
        pending.clear();
        next = 1;
    }
}
