package dev.comfyfluffy.caustica.extvk;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

/**
 * Settings for the external Vulkan path, in their own file ({@code config/caustica-extvk.properties}) so that
 * ports to other game versions do not need Caustica's main configuration. Off by default.
 */
public final class ExtVkSettings {
    public enum Mode { TEST, VOXEL, CAUSTICA }

    public enum Display { SPLIT, FULL }

    private static final String FILE = "caustica-extvk.properties";
    private static final String DEFAULT = """
            # Caustica 外挂 Vulkan（实验功能）。只在游戏使用 OpenGL 时生效；游戏使用 Vulkan 时不受影响。
            # 改完要重启游戏。日志：logs/caustica-extvk.log

            # 总开关：true 开启，false 关闭
            enabled=false

            # test：只画一个测试方块，用来检查设备和画面共享
            # voxel：用周围的方块做光追（纯色，不带贴图）
            # caustica：完整的 Caustica 光追（只支持 26.2 / 26.3）
            mode=test

            # 单独关掉某个模块，用来找出是哪里出错。多个用英文逗号隔开，留空就是全部开启。只对 caustica 模式有效：
            # entities（实体） dlss（DLSS 光线重建） dh（Distant Horizons） overlay（方块边框、名字等）
            # waving（植物摆动） cache（辐射缓存） bloom（泛光） omm（透明度微图） sky-lut（天空预计算）
            # animated-textures（大贴图的动画）
            disable=

            # 下面的选项只对 test 和 voxel 模式有效（validation 对所有模式都有效）

            # split：左边原版，右边光追，方便对比；full：整个画面都用光追
            display=split

            # 光追范围（单位：方块）。radius 是水平半径，height 是上下各多少格
            radius=48
            height=32

            # 渲染分辨率比例（0.25 - 1.0），越低越快
            scale=1.0

            # 每个像素的环境光遮蔽光线数（0 - 8）
            ao-rays=2

            # 没有移动时，每隔多少游戏刻重新扫描一次周围方块（20 刻 = 1 秒）
            rescan-ticks=100

            # Vulkan 验证层，只在排查问题时开启，需要装有 Vulkan SDK
            validation=false

            # 下面三项只对 caustica 模式和 Forge 1.20.1 有效，改完要重启游戏
            # opengl：游戏照常用 OpenGL 显示；vulkan：由 Caustica 用 Vulkan 显示整个画面（帧生成和 Reflex 需要它）
            # 和 Super Resolution 不能同时用；装着它时这一项不生效
            present=opengl

            # DLSS 帧生成：off 关闭；2 是 2 倍；3、4 是多帧生成（40 系显卡需要 MFG 解锁文件，没有就自动降到 2 倍）
            frame-generation=off

            # NVIDIA Reflex 低延迟：off、on、boost
            reflex=on
            """;

    public final boolean enabled;
    public final Mode mode;
    public final Display display;
    public final int radius;
    public final int height;
    public final float scale;
    public final int aoRays;
    public final int rescanTicks;
    public final boolean validation;
    /** Caustica shows the whole picture through its own Vulkan swapchain. */
    public final boolean vulkanPresent;
    /** Frames shown per rendered frame: 1 is off, 2 to 4 with DLSS frame generation. */
    public final int frameGeneration;
    /** 0 off, 1 on, 2 boost. */
    public final int reflex;
    /** HDR10 output through the Vulkan swapchain; only with frame generation off. */
    public final boolean hdr;
    private final Set<String> disabled = new TreeSet<>();

    private ExtVkSettings(Properties p) {
        enabled = Boolean.parseBoolean(text(p, "enabled", "false"));
        mode = switch (text(p, "mode", "test")) {
            case "caustica" -> Mode.CAUSTICA;
            case "voxel" -> Mode.VOXEL;
            default -> Mode.TEST;
        };
        display = "full".equals(text(p, "display", "split")) ? Display.FULL : Display.SPLIT;
        radius = (int) number(p, "radius", 48, 16, 96);
        height = (int) number(p, "height", 32, 8, 64);
        scale = (float) number(p, "scale", 1.0, 0.25, 1.0);
        aoRays = (int) number(p, "ao-rays", 2, 0, 8);
        rescanTicks = (int) number(p, "rescan-ticks", 100, 20, 12000);
        validation = Boolean.parseBoolean(text(p, "validation", "false"));
        vulkanPresent = "vulkan".equals(text(p, "present", "opengl"));
        frameGeneration = switch (text(p, "frame-generation", "off")) {
            case "2", "2x", "on", "true" -> 2;
            case "3", "3x" -> 3;
            case "4", "4x" -> 4;
            default -> 1;
        };
        reflex = switch (text(p, "reflex", "on")) {
            case "off", "false" -> 0;
            case "boost" -> 2;
            default -> 1;
        };
        hdr = vulkanPresent && "on".equals(text(p, "hdr", "off"));
        for (String name : text(p, "disable", "").split(",")) {
            if (!name.isBlank()) {
                disabled.add(name.trim());
            }
        }
    }

    /** Never throws: unreadable settings mean the feature stays off. */
    public static ExtVkSettings load(Path gameDir) {
        Properties p = new Properties();
        try {
            Path file = gameDir.resolve("config").resolve(FILE);
            if (!Files.isRegularFile(file)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, DEFAULT, StandardCharsets.UTF_8);
            }
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                p.load(reader);
            }
        } catch (IOException | IllegalArgumentException e) {
            p.clear();
        }
        return new ExtVkSettings(p);
    }

    private static String text(Properties p, String key, String fallback) {
        String value = System.getProperty("caustica.extvk." + key, p.getProperty(key, fallback));
        return value.trim().toLowerCase(Locale.ROOT);
    }

    private static double number(Properties p, String key, double fallback, double min, double max) {
        double value;
        try {
            value = Double.parseDouble(text(p, key, Double.toString(fallback)));
        } catch (NumberFormatException e) {
            value = fallback;
        }
        return Double.isFinite(value) ? Math.max(min, Math.min(max, value)) : fallback;
    }

    /** Whether the user switched this module of the full renderer off. */
    public boolean disabled(String module) {
        return disabled.contains(module);
    }

    @Override
    public String toString() {
        return "enabled=" + enabled + " mode=" + mode + " display=" + display + " radius=" + radius + " height=" + height
                + " scale=" + scale + " aoRays=" + aoRays + " rescanTicks=" + rescanTicks + " validation=" + validation
                + " disable=" + disabled + " present=" + (vulkanPresent ? "vulkan" : "opengl")
                + " frameGeneration=" + frameGeneration + "x reflex=" + reflex + " hdr=" + hdr;
    }
}
