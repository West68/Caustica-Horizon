package dev.comfyfluffy.caustica.legacy;

import com.mojang.blaze3d.vertex.VertexFormat;
import dev.comfyfluffy.caustica.CausticaMod;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * What the ray tracer needs to know about a render type. The game hides this, so it is read by reflection, once
 * per render type. Render thread only.
 *
 * @param texture null when there is none
 * @param blends  anything but plain opaque or cut-out drawing
 * @param opaque  certainly without holes; everything unknown keeps its alpha test
 * @param skip    not something that light can hit
 * @param glint   an enchantment glint pass: not geometry of its own, it decorates the faces it repeats
 */
public record RenderTypeInfo(String name, ResourceLocation texture, VertexFormat.Mode mode, boolean blends,
                             boolean opaque, boolean skip, boolean glint) {
    private static final Set<String> OPAQUE = Set.of("solid", "entity_solid");
    private static final Set<String> SKIPPED = Set.of("entity_shadow", "water_mask", "outline", "dragon_rays_depth",
            "dragon_explosion_alpha", "lines", "line_strip");
    /** Weak: some render types are created again every frame. */
    private static final Map<RenderType, RenderTypeInfo> KNOWN = new WeakHashMap<>();

    private static boolean prepared;
    private static boolean reported;
    private static int modTypesLogged;
    private static Field nameField;
    private static Method stateMethod;
    private static Field textureField;
    private static Field transparencyField;
    private static Method textureMethod;

    public static RenderTypeInfo of(RenderType type) {
        RenderTypeInfo known = KNOWN.get(type);
        if (known == null) {
            known = read(type);
            KNOWN.put(type, known);
        }
        return known;
    }

    /**
     * Oculus/Iris wrap some types (lightning, which also draws the dragon's death rays) in a type of their own
     * that hides the real name, texture and blending; what is inside is what the game draws.
     */
    private static RenderType unwrap(RenderType type) {
        for (int depth = 0; depth < 4; depth++) {
            Method unwrap = UNWRAP.computeIfAbsent(type.getClass(), c -> {
                try {
                    Method m = c.getMethod("unwrap");
                    return RenderType.class.isAssignableFrom(m.getReturnType()) ? m : null;
                } catch (NoSuchMethodException e) {
                    return null;
                }
            });
            if (unwrap == null) {
                return type;
            }
            try {
                Object inner = unwrap.invoke(type);
                if (!(inner instanceof RenderType next) || next == type) {
                    return type;
                }
                type = next;
            } catch (Throwable t) {
                return type;
            }
        }
        return type;
    }

    private static final Map<Class<?>, Method> UNWRAP = new java.util.HashMap<>();

    private static RenderTypeInfo read(RenderType type) {
        type = unwrap(type);
        String name = "unknown";
        ResourceLocation texture = null;
        boolean blends = false;
        try {
            prepare();
            name = (String) nameField.get(type);
            if (stateMethod.getDeclaringClass().isInstance(type)) {
                Object state = stateMethod.invoke(type);
                texture = ((Optional<?>) textureMethod.invoke(textureField.get(state))).map(ResourceLocation.class::cast).orElse(null);
                blends = !"no_transparency".equals(nameField.get(transparencyField.get(state)));
            }
        } catch (Throwable t) {
            if (!reported) {
                reported = true;
                CausticaMod.LOGGER.warn("Cannot read render type {}; such geometry is drawn plain white (reported once)", type, t);
            }
        }
        if ("end_portal".equals(name) || "end_gateway".equals(name)) {
            // 1.20.1 reports the first of the two (end_sky), but the portal shading layers the second one.
            // Its two textures sit in a multi-texture state with no single cutout texture; the portal material is
            // recognised by this one (PortalMaterials), as in the newer versions.
            texture = ResourceLocation.tryParse("minecraft:textures/entity/end_portal.png");
        }
        boolean composite = stateMethod != null && stateMethod.getDeclaringClass().isInstance(type);
        if ((texture == null || !"minecraft".equals(texture.getNamespace()) || !composite || name.startsWith("end_")
                || name.contains("lightning")) && modTypesLogged < 300) {
            // Once per unusual render type: when a mod's model is missing or white, the log says what it was drawn with.
            modTypesLogged++;
            CausticaMod.LOGGER.info("[Caustica RT] render type {} ({}): texture {}, mode {}, composite {}",
                    name, type.getClass().getName(), texture, type.mode(), composite);
        }
        boolean skip = SKIPPED.contains(name) || name.contains("glint") || name.startsWith("crumbling") || name.startsWith("debug")
                || switch (type.mode()) {
                    case QUADS, TRIANGLES, TRIANGLE_STRIP, TRIANGLE_FAN -> false;
                    default -> true;
                };
        return new RenderTypeInfo(name, texture, type.mode(), blends, !blends && OPAQUE.contains(name), skip, name.contains("glint"));
    }

    private static void prepare() throws ReflectiveOperationException {
        if (prepared) {
            return;
        }
        String renderer = "net.minecraft.client.renderer.";
        nameField = RenderStateShard.class.getDeclaredField("name");
        stateMethod = Class.forName(renderer + "RenderType$CompositeRenderType").getDeclaredMethod("state");
        Class<?> state = stateMethod.getReturnType();
        textureField = state.getDeclaredField("textureState");
        transparencyField = state.getDeclaredField("transparencyState");
        textureMethod = textureField.getType().getDeclaredMethod("cutoutTexture");
        nameField.setAccessible(true);
        stateMethod.setAccessible(true);
        textureField.setAccessible(true);
        transparencyField.setAccessible(true);
        textureMethod.setAccessible(true);
        prepared = true;
    }
}
