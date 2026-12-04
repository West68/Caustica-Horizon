package dev.comfyfluffy.caustica.client;

import dev.comfyfluffy.caustica.CausticaConfig;
import dev.comfyfluffy.caustica.forge.ExtVkOptions;
import dev.comfyfluffy.caustica.rt.host.ExternalMfg;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The 26.2 settings screen (EnhancedOptionsScreen) for Forge 1.20.1: the same three levels (home, page, group),
 * headers, a reset button on every row, page and full reset, built on 1.20.1's list widget. The frame generation
 * page holds the external presenter's settings, which take effect after a restart.
 */
public final class LegacyOptionsScreen extends Screen {
    private static final int ROW_WIDTH = 310;
    private static final int RESET_WIDTH = 44;
    private static final int GAP = 4;
    private static final int CONTROL_WIDTH = ROW_WIDTH - RESET_WIDTH - GAP;

    private final Screen lastScreen;
    private final String category;
    private final int section;
    private boolean confirmResetAll;
    private Rows list;
    private final Map<Button, RtVideoOptions.Row> resetButtons = new HashMap<>();

    public LegacyOptionsScreen(Screen parent) {
        this(parent, "home", -1);
    }

    private LegacyOptionsScreen(Screen parent, String category, int section) {
        super(section < 0 ? Component.translatable("caustica.enhanced." + category)
                : Component.translatable(sections(category).get(section).titleKey()));
        this.lastScreen = parent;
        this.category = category;
        this.section = section;
    }

    /** 26.2's groups, without the ones the external presenter has no use for. */
    private static List<RtVideoOptions.Section> sections(String category) {
        List<RtVideoOptions.Section> all = new ArrayList<>();
        for (RtVideoOptions.Section s : RtVideoOptions.sections(category)) {
            if (!s.titleKey().endsWith(".hdr")) {
                all.add(s);
            }
        }
        return all;
    }

    @Override
    public void tick() {
        super.tick();
        resetButtons.forEach((button, row) -> button.active = !row.isDefault());
    }

    @Override
    protected void init() {
        resetButtons.clear();
        list = new Rows(minecraft, width, height);
        if (category.equals("home")) {
            home();
        } else if (category.equals("fg")) {
            list.header(Component.translatable("caustica.enhanced.section.frameGeneration"));
            for (OptionInstance<?> option : ExtVkOptions.all()) {
                list.add(option.createButton(minecraft.options, 0, 0, ROW_WIDTH));
            }
            list.header(Component.translatable("caustica.enhanced.section.status"));
            list.text("以上设置写入 config/caustica-extvk.properties，重启游戏后生效");
            list.text("MFG: " + ExternalMfg.status());
        } else {
            page();
        }
        addWidget(list);
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(width / 2 - 100, height - 27, 200, 20).build());
    }

    private void home() {
        list.header(Component.translatable("caustica.enhanced.current",
                Component.translatable("caustica.enhanced.current." + RtVideoOptions.visualPresetName())));
        list.add(Button.builder(Component.translatable("caustica.enhanced.preset.itrp"), b -> preset("itrp")).width(150).build(),
                Button.builder(Component.translatable("caustica.enhanced.preset.original"), b -> preset("original")).width(150).build());
        list.add(Button.builder(Component.translatable("caustica.enhanced.preset.itrpSelect"), b -> preset("itrp_select"))
                .width(ROW_WIDTH).build());
        list.header(Component.translatable("caustica.enhanced.section.pages"));
        for (String page : RtVideoOptions.PAGES) {
            list.add(Button.builder(Component.translatable("caustica.enhanced." + page),
                    b -> minecraft.setScreen(new LegacyOptionsScreen(this, page, -1))).width(ROW_WIDTH).build());
        }
        list.add(Button.builder(Component.translatable(confirmResetAll ? "caustica.enhanced.reset.allConfirm" : "caustica.enhanced.reset.all"), b -> {
            if (!confirmResetAll) {
                confirmResetAll = true;
                refresh();
                return;
            }
            RtVideoOptions.PAGES.forEach(RtVideoOptions::resetPage);
            confirmResetAll = false;
            CausticaConfig.save();
            refresh();
        }).width(ROW_WIDTH).build());
    }

    private void page() {
        List<RtVideoOptions.Section> sections = sections(category);
        if (section < 0 && sections.size() > 1) {
            // Second level: one button per group; each opens its own page (third level) with only those settings.
            for (int i = 0; i < sections.size(); i++) {
                int index = i;
                list.add(Button.builder(Component.translatable("caustica.enhanced.section.open",
                                Component.translatable(sections.get(i).titleKey())),
                        b -> minecraft.setScreen(new LegacyOptionsScreen(this, category, index))).width(ROW_WIDTH).build());
            }
        } else {
            for (RtVideoOptions.Section shown : section < 0 ? sections : List.of(sections.get(section))) {
                if (section < 0) {
                    list.header(Component.translatable(shown.titleKey()));
                }
                for (RtVideoOptions.Row row : shown.rows()) {
                    if (row.option() != null) {
                        list.add(row.option().createButton(minecraft.options, 0, 0, CONTROL_WIDTH), resetButton(row));
                    }
                }
            }
        }
        list.add(Button.builder(Component.translatable("caustica.enhanced.reset.page"), b -> {
            if (section >= 0) {
                sections.get(section).rows().forEach(RtVideoOptions.Row::reset);
            } else {
                RtVideoOptions.resetPage(category);
            }
            CausticaConfig.save();
            refresh();
        }).width(ROW_WIDTH).build());
    }

    private Button resetButton(RtVideoOptions.Row row) {
        Button button = Button.builder(Component.translatable("caustica.enhanced.reset.button"), b -> {
            row.reset();
            CausticaConfig.save();
            refresh();
        }).width(RESET_WIDTH).build();
        boolean resettable = !row.settings().isEmpty();
        button.active = resettable && !row.isDefault();
        button.visible = resettable;
        if (resettable) {
            resetButtons.put(button, row);
            button.setTooltip(Tooltip.create(Component.translatable("caustica.enhanced.reset.tooltip")));
        }
        return button;
    }

    private void preset(String name) {
        RtVideoOptions.applyVisualPreset(name);
        CausticaConfig.save();
        refresh();
    }

    /** Widgets read the settings when created: a fresh screen, with the scroll position kept. */
    private void refresh() {
        double scroll = list == null ? 0 : list.getScrollAmount();
        LegacyOptionsScreen next = new LegacyOptionsScreen(lastScreen, category, section);
        next.confirmResetAll = confirmResetAll;
        minecraft.setScreen(next);
        if (next.list != null) {
            next.list.setScrollAmount(scroll);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        list.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, 15, 0xFFFFFF);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(lastScreen);
    }

    @Override
    public void removed() {
        CausticaConfig.save();
        super.removed();
    }

    /** 1.20.1's OptionsList only takes options; this one takes headers, text and any widgets, like 26.2's. */
    private static final class Rows extends ContainerObjectSelectionList<Line> {
        Rows(Minecraft minecraft, int width, int height) {
            super(minecraft, width, height, 32, height - 32, 25);
        }

        void header(Component text) {
            addEntry(new Line(List.of(), text, 0xFFFFFF));
        }

        void text(String text) {
            addEntry(new Line(List.of(), Component.literal(text), 0xA0A0A0));
        }

        void add(AbstractWidget... widgets) {
            addEntry(new Line(List.of(widgets), null, 0));
        }

        @Override
        public int getRowWidth() {
            return ROW_WIDTH;
        }

        @Override
        protected int getScrollbarPosition() {
            return width / 2 + ROW_WIDTH / 2 + 10;
        }
    }

    private static final class Line extends ContainerObjectSelectionList.Entry<Line> {
        private final List<AbstractWidget> widgets;
        private final Component label;
        private final int color;

        Line(List<AbstractWidget> widgets, Component label, int color) {
            this.widgets = widgets;
            this.label = label;
            this.color = color;
        }

        @Override
        public void render(GuiGraphics graphics, int index, int top, int left, int width, int height, int mouseX, int mouseY,
                           boolean hovered, float partialTick) {
            if (label != null) {
                var font = Minecraft.getInstance().font;
                graphics.drawCenteredString(font, label, left + width / 2, top + (height - font.lineHeight) / 2, color);
                return;
            }
            int x = left;
            for (AbstractWidget widget : widgets) {
                widget.setX(x);
                widget.setY(top);
                widget.render(graphics, mouseX, mouseY, partialTick);
                x += widget.getWidth() + GAP;
            }
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return widgets;
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return widgets;
        }
    }
}
