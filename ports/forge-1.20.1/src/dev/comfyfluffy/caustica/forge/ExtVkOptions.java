package dev.comfyfluffy.caustica.forge;

import com.mojang.serialization.Codec;
import dev.comfyfluffy.caustica.extvk.ExtVkSettings;
import net.minecraft.client.OptionInstance;
import net.minecraft.network.chat.Component;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * The settings of config/caustica-extvk.properties as game options. Some take effect at once (loadLive and the
 * option's own setter), the rest after a restart (marked in their tooltips); the file keeps its comments, only the
 * changed line is rewritten.
 */
public final class ExtVkOptions {
    private static final Logger LOGGER = LoggerFactory.getLogger("Caustica");
    private static final String RESTART = "（重启游戏后生效）";

    private ExtVkOptions() {
    }

    public static OptionInstance<?>[] all() {
        ExtVkSettings s = ExtVkSettings.load(FMLPaths.GAMEDIR.get());
        return new OptionInstance<?>[] {
            OptionInstance.createBoolean("外挂光追", OptionInstance.cachedConstantTooltip(
                    Component.literal("关闭后游戏恢复原版画面" + RESTART)), s.enabled, on -> write("enabled", on.toString())),
            choice("画面显示", "Vulkan：由 Caustica 显示画面，帧生成和 Reflex 需要它。\nOpenGL：游戏照常显示，没有帧生成。" + RESTART,
                    List.of("vulkan", "opengl"), s.vulkanPresent ? "vulkan" : "opengl",
                    v -> v.equals("vulkan") ? "Vulkan" : "OpenGL", v -> write("present", v)),
            frameGeneration(),
            OptionInstance.createBoolean("HDR 输出", OptionInstance.cachedConstantTooltip(Component.literal(
                    "高光更亮的 HDR10 画面。需要：Windows 显示设置里打开 HDR、画面显示选 Vulkan、帧生成关闭；"
                            + "条件不满足时自动用普通画面。" + RESTART)), s.hdr, on -> write("hdr", on ? "on" : "off")),
            OptionInstance.createBoolean("光追雨雪", OptionInstance.cachedConstantTooltip(Component.literal(
                    "雨和雪进光追画面（立即生效）。下雨时画面拖影可以先关掉它对比。")), dev.comfyfluffy.caustica.legacy.LegacyWeather.enabled,
                    on -> { dev.comfyfluffy.caustica.legacy.LegacyWeather.enabled = on; write("weather", on ? "on" : "off"); }),
            OptionInstance.createBoolean("光追第一人称手", OptionInstance.cachedConstantTooltip(Component.literal(
                    "手和手里的东西进光追画面（立即生效）。关掉后由游戏照常画手。")), FirstPersonHands.enabled,
                    on -> { FirstPersonHands.enabled = on; write("hands", on ? "on" : "off"); }),
            OptionInstance.createBoolean("模组兜底显示", OptionInstance.cachedConstantTooltip(Component.literal(
                    "自己用 OpenGL 画东西、没进光追的模组内容，按原版画法补回画面上（立即生效）。\n看到奇怪的原版色块时可以关掉对比。")),
                    GlFallback.enabled, on -> { GlFallback.enabled = on; write("gl-fallback", on ? "on" : "off"); }),
            OptionInstance.createBoolean("游戏自己画地形", OptionInstance.cachedConstantTooltip(Component.literal(
                    "光追开着时，游戏是否还用 OpenGL 再画一遍地形（立即生效）。这一遍会被光追画面盖住，关掉能省显卡。\n"
                            + "选择框穿墙、模组内容补不回来时可以打开对比。")), !GlTerrain.skipWhileTracing,
                    on -> { GlTerrain.skipWhileTracing = !on; write("gl-terrain", on ? "on" : "off"); }),
            OptionInstance.createBoolean("动画贴图缓冲上传", OptionInstance.cachedConstantTooltip(Component.literal(
                    "水、岩浆等动画贴图换帧时不让游戏等显卡（立即生效）。\n帧率掉到十几帧上不来时有用；画面奇怪时可以关掉对比。")),
                    AnimUploads.enabled, on -> { AnimUploads.enabled = on; write("anim-buffer", on ? "on" : "off"); }),
            OptionInstance.createBoolean("截获模组绘制", OptionInstance.cachedConstantTooltip(Component.literal(
                    "模组自己用 OpenGL 画的模型，读出顶点放进光追画面（立即生效）。\n出现多余的色块或面片时可以关掉对比。")),
                    DirectDraws.enabled, on -> { DirectDraws.enabled = on; write("direct-draws", on ? "on" : "off"); }),
            choice("Reflex 低延迟", "降低操作到画面的延迟；加强模式会让显卡保持高频。" + RESTART,
                    List.of("off", "on", "boost"), switch (s.reflex) { case 0 -> "off"; case 2 -> "boost"; default -> "on"; },
                    v -> switch (v) { case "off" -> "关"; case "boost" -> "加强"; default -> "开"; }, v -> write("reflex", v)),
        };
    }

    /** Also stands in for the 26.2 frame generation option (which drives Streamline) on the frame generation page. */
    public static OptionInstance<Integer> frameGeneration() {
        int current = ExtVkSettings.load(FMLPaths.GAMEDIR.get()).frameGeneration;
        return new OptionInstance<>("帧生成",
                OptionInstance.cachedConstantTooltip(Component.literal(
                        "DLSS 帧生成，需要画面显示选 Vulkan（立即生效）。3 倍、4 倍需要 MFG 解锁文件，驱动不支持时自动降到 2 倍。\n"
                                + "启动时开着 HDR 输出的话，帧生成要关掉 HDR 并重启后才能用。")),
                (caption, v) -> Component.literal(caption.getString() + ": " + (v <= 1 ? "关" : v + " 倍")),
                new OptionInstance.Enum<>(List.of(1, 2, 3, 4), Codec.INT), Math.max(1, Math.min(4, current)),
                v -> {
                    dev.comfyfluffy.caustica.extvk.ExtVkPresenter.setFrameGeneration(v);
                    write("frame-generation", v <= 1 ? "off" : Integer.toString(v));
                });
    }

    private static OptionInstance<String> choice(String caption, String tooltip, List<String> values, String current,
                                                 Function<String, String> label, java.util.function.Consumer<String> onChange) {
        return new OptionInstance<>(caption, OptionInstance.cachedConstantTooltip(Component.literal(tooltip)),
                (c, v) -> Component.literal(c.getString() + ": " + label.apply(v)),
                new OptionInstance.Enum<>(values, Codec.STRING), values.contains(current) ? current : values.get(0), onChange);
    }

    /** Reads the settings that take effect at once (not part of ExtVkSettings). */
    static void loadLive() {
        try {
            Path file = FMLPaths.GAMEDIR.get().resolve("config").resolve("caustica-extvk.properties");
            if (Files.exists(file)) {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    String compact = line.trim().replace(" ", "");
                    // Stages of the game's own OpenGL world that stay undrawn under ray tracing (see GlWorldSkip).
                    if (compact.startsWith("gl-skip=")) {
                        GlWorldSkip.set(compact.substring("gl-skip=".length()));
                    }
                    if (compact.equals("hands=off")) {
                        FirstPersonHands.enabled = false;
                    }
                    if (line.trim().replace(" ", "").equals("direct-draws=off")) {
                        DirectDraws.enabled = false;
                    }
                    if (line.trim().replace(" ", "").equals("gl-terrain=on")) {
                        GlTerrain.skipWhileTracing = false;
                    }
                    if (line.trim().replace(" ", "").equals("anim-buffer=off")) {
                        AnimUploads.enabled = false;
                    }
                    if (line.trim().replace(" ", "").equals("gl-fallback=off")) {
                        GlFallback.enabled = false;
                    }
                    if (line.trim().replace(" ", "").equals("weather=off")) {
                        dev.comfyfluffy.caustica.legacy.LegacyWeather.enabled = false;
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[Caustica] could not read the live settings", e);
        }
    }

    /** Replaces the key's line (or appends it); the rest of the file stays as it is. */
    static synchronized void write(String key, String value) {
        try {
            ExtVkSettings.load(FMLPaths.GAMEDIR.get()); // writes the commented default file if there is none
            Path file = FMLPaths.GAMEDIR.get().resolve("config").resolve("caustica-extvk.properties");
            List<String> lines = new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8));
            boolean found = false;
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i).trim();
                if (line.startsWith(key + "=") || line.startsWith(key + " =")) {
                    lines.set(i, key + "=" + value);
                    found = true;
                }
            }
            if (!found) {
                lines.add(key + "=" + value);
            }
            Files.write(file, lines, StandardCharsets.UTF_8);
            LOGGER.info("[Caustica] {}={} saved", key, value);
        } catch (Exception e) {
            LOGGER.warn("[Caustica] could not save {}={}", key, value, e);
        }
    }
}
