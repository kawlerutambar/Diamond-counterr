package com.diamondcounter;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.stats.Stat;
import net.minecraft.stats.StatType;
import net.minecraft.stats.Stats;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Read-only stats HUD. It only reads the stats Minecraft already saves in the world
 * and never changes gameplay. Open the Stats Hub menu (default key O) to choose which
 * stats to show and set a goal for each one.
 *
 * Keys (changeable in Options > Controls > Diamond Counter):
 *   O = open Stats Hub     K = show/hide     L = next spot     Arrow keys = nudge
 *   Page Up / Page Down = bigger / smaller   C = text color    B = background
 *   R = refresh now        M = ignore dropped items (for "picked up" stats)
 *   I = item icons on/off       J = "Mode:" text on/off
 *   G = progress bar on/off     P = percentage on/off     N = short numbers (1M) on/off
 * Everything is saved automatically in config/diamondcounter.txt.
 */
public class DiamondCounterClient implements ClientModInitializer {
    public record Tracker(String type, String value, long goal) { }

    // 0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right, 4 top-center, 5 bottom-center
    private static final int PRESETS = 6;
    private static final int MARGIN = 6, BOTTOM_CLEAR = 40, ROW_H = 24;
    public static final int MAX_TRACKERS = 6;

    private static final int[] ACCENTS = { 0xFF55FFFF, 0xFF55FF55, 0xFFFFAA00, 0xFFFF5555, 0xFFFF55FF, 0xFFFFFFFF };
    // black, dark blue, dark green, dark red, solid black, no background
    private static final int[] BACKGROUNDS = { 0xAA000000, 0xAA101040, 0xAA0B3010, 0xAA401010, 0xFF000000, 0x00000000 };

    public static final List<Tracker> trackers = new ArrayList<>();
    private static long[] counts = new long[0];
    // Each world keeps its own stat list in <world folder>/statshub.txt
    private static Path worldFile = null;

    private static boolean visible = true;
    private static int scalePct = 100, accent = 0, bg = 0;
    private static int preset = 0, offX = 0, offY = 0;
    private static boolean dirty = false;
    // false = match Minecraft's own stat exactly.
    // true  = for "picked up" stats, also subtract "dropped" so drop + re-pickup adds nothing.
    private static boolean subtractDropped = false;
    private static boolean forceRefresh = true;
    private static boolean showBar = true;        // progress bar under each stat
    private static boolean showPercent = false;
    private static boolean showIcons = true;      // item picture next to each stat
    private static boolean showModeLine = true;   // "Mode: ..." line at the bottom of the box
    private static String toastText = null;       // small pop-up message
    private static long toastUntil = 0;
    private static boolean shortNums = false;     // 1M instead of 1,000,000   // "(13.9%)" after the numbers
    private static KeyMapping toggleKey, cycleKey, upKey, downKey, leftKey, rightKey,
            biggerKey, smallerKey, colorKey, bgKey, refreshKey, modeKey, menuKey,
            barKey, percentKey, shortKey, iconKey, modeLineKey;

    // Own group in Options > Controls, like other mods
    private static final KeyMapping.Category CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("diamondcounter", "main"));

    private static KeyMapping key(String name, int glfw) {
        return KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.diamondcounter." + name, InputConstants.Type.KEYSYM, glfw, CATEGORY));
    }

    private static Path cfg() { return FabricLoader.getInstance().getConfigDir().resolve("diamondcounter.txt"); }

    // ---------- stat helpers ----------

    public static String pretty(String id) {
        String p = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        return p.replace('_', ' ').replace('/', ' ');
    }

    public static String label(String type, String value) {
        return pretty(value) + " (" + pretty(type) + ")";
    }

    /** Every stat Minecraft knows: {typeId, valueId, readable label}. */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public static List<String[]> allStats() {
        List<String[]> out = new ArrayList<>();
        for (StatType<?> st : BuiltInRegistries.STAT_TYPE) {
            Identifier tid = BuiltInRegistries.STAT_TYPE.getKey(st);
            Registry reg = st.getRegistry();
            for (Identifier vid : (Set<Identifier>) reg.keySet()) {
                out.add(new String[] { tid.toString(), vid.toString(), label(tid.toString(), vid.toString()) });
            }
        }
        return out;
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static Stat<?> resolve(String type, String value) {
        try {
            Identifier tid = Identifier.parse(type);
            if (!BuiltInRegistries.STAT_TYPE.containsKey(tid)) return null;
            StatType st = BuiltInRegistries.STAT_TYPE.getValue(tid);
            Identifier vid = Identifier.parse(value);
            Registry reg = st.getRegistry();
            if (!reg.containsKey(vid)) return null;
            return st.get(reg.getValue(vid));
        } catch (Exception e) {
            return null;
        }
    }

    public static String modeName() {
        return subtractDropped ? "Ignore dropped" : "Match Minecraft";
    }

    public static boolean barOn() { return showBar; }
    public static boolean percentOn() { return showPercent; }
    public static boolean shortOn() { return shortNums; }
    public static boolean iconsOn() { return showIcons; }
    public static boolean modeLineOn() { return showModeLine; }

    /** Shows a small message at the top of the screen for a couple of seconds. */
    public static void toast(String text) {
        toastText = text;
        toastUntil = System.currentTimeMillis() + 2500;
    }

    private static void drawToast(GuiGraphicsExtractor g) {
        if (toastText == null || System.currentTimeMillis() > toastUntil) return;
        var mc = Minecraft.getInstance();
        int sw = mc.getWindow().getGuiScaledWidth();
        int tw = mc.font.width(toastText) + 12;
        int tx = (sw - tw) / 2;
        g.fill(tx, 22, tx + tw, 38, 0xCC000000);
        g.text(mc.font, toastText, tx + 6, 26, 0xFFFFFFFF, true);
    }

    private static String onOff(boolean b) { return b ? "ON" : "OFF"; }

    public static void toggleShort() {
        shortNums = !shortNums;
        save();
        toast("Numbers: " + (shortNums ? "Short (1M)" : "Full (1,000,000)"));
    }

    public static void toggleIcons() { showIcons = !showIcons; save(); toast("Item icons: " + onOff(showIcons)); }
    public static void toggleModeLine() { showModeLine = !showModeLine; save(); toast("Mode text: " + onOff(showModeLine)); }

    // ---- item pictures ----
    private static final Map<String, ItemStack> ICONS = new HashMap<>();
    private static java.lang.reflect.Method itemMethod;
    private static boolean itemTried = false;

    private static ItemStack iconFor(Tracker t) {
        String key = t.type() + "|" + t.value();
        ItemStack cached = ICONS.get(key);
        if (cached != null) return cached;
        ItemStack out = ItemStack.EMPTY;
        try {
            Identifier vid = Identifier.parse(t.value());
            Item item = null;
            switch (t.type()) {
                case "minecraft:mined" -> {
                    if (BuiltInRegistries.BLOCK.containsKey(vid)) item = BuiltInRegistries.BLOCK.getValue(vid).asItem();
                }
                case "minecraft:killed", "minecraft:killed_by" -> {
                    Identifier egg = Identifier.fromNamespaceAndPath(vid.getNamespace(), vid.getPath() + "_spawn_egg");
                    if (BuiltInRegistries.ITEM.containsKey(egg)) item = BuiltInRegistries.ITEM.getValue(egg);
                }
                case "minecraft:custom" -> {
                    String p = vid.getPath();
                    if (p.contains("time")) item = Items.CLOCK;
                    else if (p.endsWith("_one_cm")) item = Items.LEATHER_BOOTS;
                    else if (p.equals("deaths")) item = Items.SKELETON_SKULL;
                    else if (p.contains("kill") || p.contains("damage")) item = Items.IRON_SWORD;
                }
                default -> {
                    if (BuiltInRegistries.ITEM.containsKey(vid)) item = BuiltInRegistries.ITEM.getValue(vid);
                }
            }
            if (item != null) out = new ItemStack(item);
        } catch (Exception ignored) { }
        ICONS.put(key, out);
        return out;
    }

    // Looks up the "draw item" method by name so a rename in Minecraft can't break the build.
    private static void drawItem(GuiGraphicsExtractor g, ItemStack stack, int x, int y) {
        if (stack.isEmpty()) return;
        try {
            if (!itemTried) {
                itemTried = true;
                for (String name : new String[] { "item", "renderItem", "fakeItem" }) {
                    try {
                        itemMethod = GuiGraphicsExtractor.class.getMethod(name, ItemStack.class, int.class, int.class);
                        break;
                    } catch (NoSuchMethodException ignored) { }
                }
            }
            if (itemMethod != null) itemMethod.invoke(g, stack, x, y);
        } catch (Exception ignored) { }
    }

    /** 1,000,000 -> "1M", 138,589 -> "138.59K" when short numbers are on. */
    private static String fmt(long n) {
        if (!shortNums || n < 1000) return String.format("%,d", n);
        double v;
        String suf;
        if (n >= 1_000_000_000L) { v = n / 1e9; suf = "B"; }
        else if (n >= 1_000_000L) { v = n / 1e6; suf = "M"; }
        else { v = n / 1e3; suf = "K"; }
        String t = String.format(Locale.ROOT, "%.2f", v);
        if (t.contains(".")) t = t.replaceAll("0+$", "").replaceAll("\\.$", "");
        return t + suf;
    }

    public static void toggleBar() { showBar = !showBar; save(); toast("Progress bar: " + onOff(showBar)); }
    public static void togglePercent() { showPercent = !showPercent; save(); toast("Percentage: " + onOff(showPercent)); }

    public static void toggleMode() {
        subtractDropped = !subtractDropped;
        forceRefresh = true;
        save();
        toast("Counting mode changed: " + (subtractDropped ? "Ignore dropped items" : "Match Minecraft stats"));
    }

    public static void setTracker(String type, String value, long goal) {
        for (int i = 0; i < trackers.size(); i++) {
            Tracker t = trackers.get(i);
            if (t.type().equals(type) && t.value().equals(value)) {
                trackers.set(i, new Tracker(type, value, goal));
                save();
                forceRefresh = true;
                return;
            }
        }
        if (trackers.size() >= MAX_TRACKERS) trackers.remove(0);
        trackers.add(new Tracker(type, value, goal));
        save();
        forceRefresh = true;
    }

    public static void removeTracker(int index) {
        if (index >= 0 && index < trackers.size()) trackers.remove(index);
        save();
        forceRefresh = true;
    }

    // ---------- saving ----------

    private static Path worldFileOf(MinecraftServer server) {
        try {
            return server.getWorldPath(LevelResource.ROOT).resolve("statshub.txt");
        } catch (Exception e) {
            return null;
        }
    }

    private static void loadTrackers(Path f) {
        try {
            for (String line : Files.readAllLines(f)) {
                if (!line.startsWith("tracker=")) continue;
                String[] p = line.substring(8).split(";");
                if (p.length == 3) trackers.add(new Tracker(p[0], p[1], Long.parseLong(p[2].trim())));
            }
        } catch (Exception ignored) { /* new world: empty list */ }
    }

    private static void load() {
        try {
            for (String line : Files.readAllLines(cfg())) {
                int eq = line.indexOf('=');
                if (eq < 0) continue;
                String k = line.substring(0, eq).trim(), v = line.substring(eq + 1).trim();
                try {
                    switch (k) {
                        case "preset" -> preset = Math.floorMod(Integer.parseInt(v), PRESETS);
                        case "offsetX" -> offX = Integer.parseInt(v);
                        case "offsetY" -> offY = Integer.parseInt(v);
                        case "scale" -> scalePct = Math.max(50, Math.min(300, Integer.parseInt(v)));
                        case "accent" -> accent = Math.floorMod(Integer.parseInt(v), ACCENTS.length);
                        case "background" -> bg = Math.floorMod(Integer.parseInt(v), BACKGROUNDS.length);
                        case "subtractDropped" -> subtractDropped = Integer.parseInt(v) == 1;
                        case "showBar" -> showBar = Integer.parseInt(v) == 1;
                        case "showPercent" -> showPercent = Integer.parseInt(v) == 1;
                        case "shortNums" -> shortNums = Integer.parseInt(v) == 1;
                        case "showIcons" -> showIcons = Integer.parseInt(v) == 1;
                        case "showModeLine" -> showModeLine = Integer.parseInt(v) == 1;
                        default -> { }
                    }
                } catch (Exception ignored) { /* skip a bad line */ }
            }
        } catch (Exception ignored) { /* first run: defaults */ }
        trackers.clear();
    }

    public static void save() {
        try {
            List<String> lines = new ArrayList<>(List.of(
                    "preset=" + preset, "offsetX=" + offX, "offsetY=" + offY,
                    "scale=" + scalePct, "accent=" + accent, "background=" + bg,
                    "subtractDropped=" + (subtractDropped ? 1 : 0),
                    "showBar=" + (showBar ? 1 : 0), "showPercent=" + (showPercent ? 1 : 0),
                    "shortNums=" + (shortNums ? 1 : 0),
                    "showIcons=" + (showIcons ? 1 : 0), "showModeLine=" + (showModeLine ? 1 : 0)));
            Files.write(cfg(), lines);
        } catch (Exception ignored) { }
        if (worldFile != null) {
            try {
                List<String> tl = new ArrayList<>();
                for (Tracker t : trackers) tl.add("tracker=" + t.type() + ";" + t.value() + ";" + t.goal());
                Files.write(worldFile, tl);
            } catch (Exception ignored) { }
        }
    }

    // ---------- main ----------

    @Override
    public void onInitializeClient() {
        load();
        toggleKey = key("toggle", GLFW.GLFW_KEY_K);
        cycleKey = key("cycle", GLFW.GLFW_KEY_L);
        upKey = key("up", GLFW.GLFW_KEY_UP);
        downKey = key("down", GLFW.GLFW_KEY_DOWN);
        leftKey = key("left", GLFW.GLFW_KEY_LEFT);
        rightKey = key("right", GLFW.GLFW_KEY_RIGHT);
        biggerKey = key("bigger", GLFW.GLFW_KEY_PAGE_UP);
        smallerKey = key("smaller", GLFW.GLFW_KEY_PAGE_DOWN);
        colorKey = key("color", GLFW.GLFW_KEY_C);
        bgKey = key("background", GLFW.GLFW_KEY_B);
        refreshKey = key("refresh", GLFW.GLFW_KEY_R);
        modeKey = key("mode", GLFW.GLFW_KEY_M);
        menuKey = key("menu", GLFW.GLFW_KEY_O);
        barKey = key("bar", GLFW.GLFW_KEY_G);
        percentKey = key("percent", GLFW.GLFW_KEY_P);
        shortKey = key("short", GLFW.GLFW_KEY_N);
        iconKey = key("icons", GLFW.GLFW_KEY_I);
        modeLineKey = key("modeline", GLFW.GLFW_KEY_J);

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            var srv = mc.getSingleplayerServer();
            Path wf = srv == null ? null : worldFileOf(srv);
            if (!Objects.equals(wf, worldFile)) { // entered or left a world
                worldFile = wf;
                trackers.clear();
                counts = new long[0];
                if (wf != null) loadTrackers(wf);
                forceRefresh = true;
            }
            while (menuKey.consumeClick()) {
                if (mc.player != null && srv != null) mc.gui.setScreen(new StatsHubScreen(null));
            }
            while (toggleKey.consumeClick()) visible = !visible;
            while (cycleKey.consumeClick()) { preset = (preset + 1) % PRESETS; offX = 0; offY = 0; dirty = true; }
            while (refreshKey.consumeClick()) forceRefresh = true;
            while (modeKey.consumeClick()) toggleMode();
            while (barKey.consumeClick()) toggleBar();
            while (percentKey.consumeClick()) togglePercent();
            while (shortKey.consumeClick()) toggleShort();
            while (iconKey.consumeClick()) toggleIcons();
            while (modeLineKey.consumeClick()) toggleModeLine();
            while (colorKey.consumeClick()) { accent = (accent + 1) % ACCENTS.length; dirty = true; }
            while (bgKey.consumeClick()) { bg = (bg + 1) % BACKGROUNDS.length; dirty = true; }

            boolean moving = false;
            if (biggerKey.isDown()) { scalePct = Math.min(300, scalePct + 2); moving = true; }
            if (smallerKey.isDown()) { scalePct = Math.max(50, scalePct - 2); moving = true; }
            if (upKey.isDown()) { offY -= 2; moving = true; }
            if (downKey.isDown()) { offY += 2; moving = true; }
            if (leftKey.isDown()) { offX -= 2; moving = true; }
            if (rightKey.isDown()) { offX += 2; moving = true; }
            if (moving) dirty = true;
            else if (dirty) { save(); dirty = false; } // save once movement stops

            if (mc.player == null || mc.level == null) return;
            if (!forceRefresh && mc.level.getGameTime() % 20 != 0) return;
            forceRefresh = false;
            var server = mc.getSingleplayerServer();
            if (server == null) return;
            var sp = server.getPlayerList().getPlayer(mc.player.getUUID());
            if (sp == null) return;
            var stats = sp.getStats();
            long[] fresh = new long[trackers.size()];
            for (int i = 0; i < fresh.length; i++) {
                Tracker t = trackers.get(i);
                Stat<?> st = resolve(t.type(), t.value());
                long v = st == null ? 0 : stats.getValue(st);
                if (subtractDropped && t.type().equals("minecraft:picked_up")) {
                    try {
                        Item item = BuiltInRegistries.ITEM.getValue(Identifier.parse(t.value()));
                        v -= stats.getValue(Stats.ITEM_DROPPED.get(item));
                    } catch (Exception ignored) { }
                }
                fresh[i] = Math.max(0, v);
            }
            counts = fresh;
        });

        HudElementRegistry.attachElementAfter(VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath("diamondcounter", "hud"),
                (g, delta) -> {
                    drawToast(g);
                    if (!visible) return;
                    var mc = Minecraft.getInstance();
                    var font = mc.font;
                    int n = trackers.size();
                    if (n == 0 && mc.getSingleplayerServer() == null) return;
                    String hint = "Stats Hub: press O to add a stat";
                    String[] texts = new String[n];
                    int iconPad = showIcons ? 20 : 0;
                    int w = n == 0 ? font.width(hint) : 140;
                    for (int i = 0; i < n; i++) {
                        Tracker t = trackers.get(i);
                        long c = i < counts.length ? counts[i] : 0;
                        String pct = showPercent
                                ? String.format("  (%.1f%%)", Math.min(100.0, 100.0 * c / Math.max(1, t.goal()))) : "";
                        texts[i] = pretty(t.value()) + ": " + fmt(c) + " / " + fmt(t.goal()) + pct;
                        w = Math.max(w, font.width(texts[i]) + iconPad);
                    }
                    w += 8;
                    int rowH = showIcons ? (showBar ? 30 : 20) : (showBar ? ROW_H : 14);
                    int textDy = showIcons ? 4 : 0;
                    int barDy = showIcons ? 19 : 13;
                    int footerY = 4 + n * rowH - 3;
                    int h = n == 0 ? 16 : footerY + (showModeLine ? 12 : 1);

                    int sw = mc.getWindow().getGuiScaledWidth(), sh = mc.getWindow().getGuiScaledHeight();
                    float sc = scalePct / 100f;
                    int bw = Math.round(w * sc), bh = Math.round(h * sc);

                    int x = switch (preset) {
                        case 1, 3 -> sw - bw - MARGIN;
                        case 4, 5 -> (sw - bw) / 2;
                        default -> MARGIN;
                    };
                    int y = switch (preset) {
                        case 2, 3, 5 -> sh - bh - BOTTOM_CLEAR;
                        default -> MARGIN;
                    };
                    x = Math.max(0, Math.min(sw - bw, x + offX));
                    y = Math.max(0, Math.min(sh - bh, y + offY));

                    int color = ACCENTS[accent];
                    g.pose().pushMatrix();
                    g.pose().translate((float) x, (float) y);
                    g.pose().scale(sc, sc);
                    g.fill(0, 0, w, h, BACKGROUNDS[bg]);
                    int barW = w - 8;
                    for (int i = 0; i < n; i++) {
                        int top = 4 + i * rowH;
                        long c = i < counts.length ? counts[i] : 0;
                        long goal = Math.max(1, trackers.get(i).goal());
                        if (showIcons) drawItem(g, iconFor(trackers.get(i)), 4, top);
                        g.text(font, texts[i], 4 + iconPad, top + textDy, color, true);
                        if (showBar) {
                            int filled = (int) (barW * Math.min(1.0, (double) c / goal));
                            g.fill(4, top + barDy, 4 + barW, top + barDy + 6, 0xFF333333);
                            g.fill(4, top + barDy, 4 + filled, top + barDy + 6, color);
                        }
                    }
                    if (n == 0) g.text(font, hint, 4, 4, color, true);
                    else if (showModeLine) g.text(font, "Mode: " + modeName(), 4, footerY, 0xFFAAAAAA, true);
                    g.pose().popMatrix();
                });
    }
}
