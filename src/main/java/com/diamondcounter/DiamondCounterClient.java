package com.diamondcounter;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.stats.Stats;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Read-only HUD. Counts diamonds = (picked up - dropped), using the vanilla stats
 * the world already saves. Nothing is sent to the server; gameplay is never changed.
 *
 * Keys (changeable in Options > Controls):
 *   K = show/hide     L = jump to next spot (resets fine-tuning)
 *   Arrow keys = nudge the counter (hold to keep moving)
 *   Page Up / Page Down = bigger / smaller box (hold)
 *   C = next text+bar color     B = next box background
 * Everything is saved automatically in config/diamondcounter.txt.
 */
public class DiamondCounterClient implements ClientModInitializer {
    private static final long GOAL = 1_000_000L;
    // 0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right, 4 top-center, 5 bottom-center
    private static final int PRESETS = 6;
    private static final int PANEL_H = 30, MARGIN = 6, BOTTOM_CLEAR = 40; // keep clear of hotbar

    private static final int[] ACCENTS = { 0xFF55FFFF, 0xFF55FF55, 0xFFFFAA00, 0xFFFF5555, 0xFFFF55FF, 0xFFFFFFFF };
    // black, dark blue, dark green, dark red, solid black, no background
    private static final int[] BACKGROUNDS = { 0xAA000000, 0xAA101040, 0xAA0B3010, 0xAA401010, 0xFF000000, 0x00000000 };

    private static boolean visible = true;
    private static int scalePct = 100, accent = 0, bg = 0;
    private static long count = 0;
    private static int preset = 0, offX = 0, offY = 0;
    private static boolean dirty = false;
    private static KeyMapping toggleKey, cycleKey, upKey, downKey, leftKey, rightKey,
            biggerKey, smallerKey, colorKey, bgKey;

    // Own group in Options > Controls, like other mods
    private static final KeyMapping.Category CATEGORY =
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("diamondcounter", "main"));

    private static KeyMapping key(String name, int glfw) {
        return KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.diamondcounter." + name, InputConstants.Type.KEYSYM, glfw, CATEGORY));
    }

    private static Path cfg() { return FabricLoader.getInstance().getConfigDir().resolve("diamondcounter.txt"); }

    private static void load() {
        try {
            for (String line : Files.readAllLines(cfg())) {
                String[] p = line.split("=");
                if (p.length != 2) continue;
                int v = Integer.parseInt(p[1].trim());
                switch (p[0].trim()) {
                    case "preset" -> preset = Math.floorMod(v, PRESETS);
                    case "offsetX" -> offX = v;
                    case "offsetY" -> offY = v;
                    case "scale" -> scalePct = Math.max(50, Math.min(300, v));
                    case "accent" -> accent = Math.floorMod(v, ACCENTS.length);
                    case "background" -> bg = Math.floorMod(v, BACKGROUNDS.length);
                    default -> { }
                }
            }
        } catch (Exception ignored) { /* first run: defaults */ }
    }

    private static void save() {
        try {
            Files.write(cfg(), List.of("preset=" + preset, "offsetX=" + offX, "offsetY=" + offY,
                    "scale=" + scalePct, "accent=" + accent, "background=" + bg));
        } catch (Exception ignored) { }
    }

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

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (toggleKey.consumeClick()) visible = !visible;
            while (cycleKey.consumeClick()) { preset = (preset + 1) % PRESETS; offX = 0; offY = 0; dirty = true; }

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

            if (mc.player == null || mc.level == null || mc.level.getGameTime() % 20 != 0) return;
            var server = mc.getSingleplayerServer();
            if (server == null) return;
            var sp = server.getPlayerList().getPlayer(mc.player.getUUID());
            if (sp == null) return;
            var stats = sp.getStats();
            long net = (long) stats.getValue(Stats.ITEM_PICKED_UP.get(Items.DIAMOND))
                     - stats.getValue(Stats.ITEM_DROPPED.get(Items.DIAMOND));
            count = Math.max(0, net);
        });

        HudElementRegistry.attachElementAfter(VanillaHudElements.CHAT,
                Identifier.fromNamespaceAndPath("diamondcounter", "hud"),
                (g, delta) -> {
                    if (!visible) return;
                    var mc = Minecraft.getInstance();
                    var font = mc.font;
                    int sw = mc.getWindow().getGuiScaledWidth(), sh = mc.getWindow().getGuiScaledHeight();
                    String text = String.format("Diamonds: %,d / %,d", count, GOAL);
                    int w = Math.max(font.width(text), 140) + 8;
                    float sc = scalePct / 100f;
                    int bw = Math.round(w * sc), bh = Math.round(PANEL_H * sc);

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
                    g.fill(0, 0, w, PANEL_H, BACKGROUNDS[bg]);
                    g.drawString(font, text, 4, 4, color, true);
                    int barW = w - 8;
                    int filled = (int) (barW * Math.min(1.0, (double) count / GOAL));
                    g.fill(4, 18, 4 + barW, 24, 0xFF333333);
                    g.fill(4, 18, 4 + filled, 24, color);
                    g.pose().popMatrix();
                });
    }
}
