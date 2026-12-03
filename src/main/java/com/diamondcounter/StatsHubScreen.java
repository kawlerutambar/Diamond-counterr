package com.diamondcounter;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The Stats Hub menu: search any Minecraft stat, set a goal, and put it on screen. */
public class StatsHubScreen extends Screen {
    private static List<String[]> ALL;
    private static String searchText = "";
    private static int page = 0;
    private static String[] selected;

    private final Screen parent;
    private List<String[]> filtered = new ArrayList<>();
    private Button[] rows;
    private Button prev, next;
    private EditBox search, goalBox;
    private int rowCount, leftX, leftW, rightX, rightW;

    public StatsHubScreen(Screen parent) {
        super(Component.literal("Stats Hub"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        if (ALL == null) ALL = DiamondCounterClient.allStats();
        leftX = 10;
        leftW = Math.min(260, this.width / 2);
        rightX = leftX + leftW + 12;
        rightW = Math.max(120, this.width - rightX - 10);
        rowCount = Math.max(3, Math.min(9, (this.height - 110) / 22));

        search = new EditBox(this.font, leftX, 26, leftW, 20, Component.literal("Search"));
        search.setValue(searchText);
        search.setResponder(s -> { searchText = s; page = 0; refreshRows(); });
        this.addRenderableWidget(search);

        rows = new Button[rowCount];
        for (int i = 0; i < rowCount; i++) {
            final int idx = i;
            rows[i] = Button.builder(Component.empty(), b -> pick(idx))
                    .bounds(leftX, 52 + i * 22, leftW, 20).build();
            this.addRenderableWidget(rows[i]);
        }
        int py = 52 + rowCount * 22;
        prev = Button.builder(Component.literal("<"), b -> { page--; refreshRows(); })
                .bounds(leftX, py, 40, 20).build();
        next = Button.builder(Component.literal(">"), b -> { page++; refreshRows(); })
                .bounds(leftX + leftW - 40, py, 40, 20).build();
        this.addRenderableWidget(prev);
        this.addRenderableWidget(next);

        goalBox = new EditBox(this.font, rightX, 26, rightW, 20, Component.literal("Goal"));
        goalBox.setValue("1000000");
        this.addRenderableWidget(goalBox);
        this.addRenderableWidget(Button.builder(Component.literal("Add / Update on screen"), b -> addSelected())
                .bounds(rightX, 50, rightW, 20).build());

        List<DiamondCounterClient.Tracker> list = DiamondCounterClient.trackers;
        for (int i = 0; i < list.size(); i++) {
            final int idx = i;
            DiamondCounterClient.Tracker t = list.get(i);
            String text = "X  " + DiamondCounterClient.label(t.type(), t.value()) + "  /  " + String.format("%,d", t.goal());
            this.addRenderableWidget(Button.builder(Component.literal(text), b -> {
                DiamondCounterClient.removeTracker(idx);
                this.rebuildWidgets();
            }).bounds(rightX, 90 + i * 22, rightW, 20).build());
        }
        this.addRenderableWidget(Button.builder(
                Component.literal("Numbers: " + (DiamondCounterClient.shortOn() ? "Short (1M)" : "Full (1,000,000)")), b -> {
                    DiamondCounterClient.toggleShort();
                    b.setMessage(Component.literal("Numbers: " + (DiamondCounterClient.shortOn() ? "Short (1M)" : "Full (1,000,000)")));
                }).bounds(rightX, this.height - 100, rightW, 20).build());
        int half = (rightW - 4) / 2;
        this.addRenderableWidget(Button.builder(
                Component.literal("Icons: " + (DiamondCounterClient.iconsOn() ? "ON" : "OFF")), b -> {
                    DiamondCounterClient.toggleIcons();
                    b.setMessage(Component.literal("Icons: " + (DiamondCounterClient.iconsOn() ? "ON" : "OFF")));
                }).bounds(rightX, this.height - 124, half, 20).build());
        this.addRenderableWidget(Button.builder(
                Component.literal("Mode text: " + (DiamondCounterClient.modeLineOn() ? "ON" : "OFF")), b -> {
                    DiamondCounterClient.toggleModeLine();
                    b.setMessage(Component.literal("Mode text: " + (DiamondCounterClient.modeLineOn() ? "ON" : "OFF")));
                }).bounds(rightX + half + 4, this.height - 124, half, 20).build());
        this.addRenderableWidget(Button.builder(
                Component.literal("Bar: " + (DiamondCounterClient.barOn() ? "ON" : "OFF")), b -> {
                    DiamondCounterClient.toggleBar();
                    b.setMessage(Component.literal("Bar: " + (DiamondCounterClient.barOn() ? "ON" : "OFF")));
                }).bounds(rightX, this.height - 76, half, 20).build());
        this.addRenderableWidget(Button.builder(
                Component.literal("Percent: " + (DiamondCounterClient.percentOn() ? "ON" : "OFF")), b -> {
                    DiamondCounterClient.togglePercent();
                    b.setMessage(Component.literal("Percent: " + (DiamondCounterClient.percentOn() ? "ON" : "OFF")));
                }).bounds(rightX + half + 4, this.height - 76, half, 20).build());
        this.addRenderableWidget(Button.builder(
                Component.literal("Counting: " + DiamondCounterClient.modeName()), b -> {
                    DiamondCounterClient.toggleMode();
                    b.setMessage(Component.literal("Counting: " + DiamondCounterClient.modeName()));
                }).bounds(rightX, this.height - 52, rightW, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("Done"), b -> this.onClose())
                .bounds(rightX, this.height - 28, rightW, 20).build());

        refreshRows();
    }

    private void refreshRows() {
        String[] tokens = searchText.toLowerCase(Locale.ROOT).trim().split("\\s+");
        filtered = new ArrayList<>();
        for (String[] s : ALL) {
            String hay = s[2].toLowerCase(Locale.ROOT) + " " + s[1].toLowerCase(Locale.ROOT);
            boolean ok = true;
            for (String t : tokens) {
                if (!t.isEmpty() && !hay.contains(t)) { ok = false; break; }
            }
            if (ok) filtered.add(s);
        }
        int maxPage = Math.max(0, (filtered.size() - 1) / rowCount);
        page = Math.max(0, Math.min(page, maxPage));
        for (int i = 0; i < rowCount; i++) {
            int idx = page * rowCount + i;
            if (idx < filtered.size()) {
                rows[i].setMessage(Component.literal(filtered.get(idx)[2]));
                rows[i].visible = true;
            } else {
                rows[i].visible = false;
            }
        }
        prev.active = page > 0;
        next.active = page < maxPage;
    }

    private void pick(int rowIndex) {
        int idx = page * rowCount + rowIndex;
        if (idx >= 0 && idx < filtered.size()) selected = filtered.get(idx);
    }

    private void addSelected() {
        if (selected == null) return;
        long goal;
        try {
            goal = Long.parseLong(goalBox.getValue().replace(",", "").replace(" ", "").trim());
        } catch (Exception e) {
            return;
        }
        if (goal <= 0) return;
        DiamondCounterClient.setTracker(selected[0], selected[1], goal);
        this.rebuildWidgets();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float delta) {
        super.extractRenderState(g, mouseX, mouseY, delta);
        g.text(this.font, "Stats Hub  -  search any stat, click it, set a goal", leftX, 4, 0xFFFFFFFF, true);
        g.text(this.font, "Search:", leftX, 16, 0xFFAAAAAA, true);
        String sel = selected == null ? "Click a stat in the list" : "Selected: " + selected[2];
        g.text(this.font, sel, rightX, 4, 0xFF55FFFF, true);
        g.text(this.font, "Goal (a number):", rightX, 16, 0xFFAAAAAA, true);
        g.text(this.font, "On screen now (click to remove):", rightX, 76, 0xFFAAAAAA, true);
        int py = 52 + rowCount * 22;
        g.text(this.font, "Page " + (page + 1) + "  -  " + filtered.size() + " stats", leftX + 48, py + 6, 0xFFAAAAAA, true);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(parent);
    }
}
