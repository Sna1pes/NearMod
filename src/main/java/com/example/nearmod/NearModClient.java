package com.example.nearmod;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class NearModClient implements ClientModInitializer {
public static final Logger LOGGER = LoggerFactory.getLogger("NearMod");
private static final double MAX_RADIUS_SQ = 100.0 * 100.0;
private static final long HOLD_MS = 30_000;   // сколько держать ударенного: 30 секунд
private static final int MAX_HIT = 3;         // максимум ников в красном блоке — 3
private static final int MAX_LINE_W = 150;    // жёсткая граница ширины панели, px
private static final int MAX_HIT_W = 120;     // жёсткая граница ширины красного блока, px
private static KeyBinding openConfig;
private static KeyBinding togglePanel;

// ===== Палитра (ARGB) =====
private static final int COL_BG         = 0xC0101018;
private static final int COL_BG_TOP     = 0xC01A1A2E;
private static final int COL_BORDER     = 0x508090C0;
private static final int COL_ACCENT     = 0xFF4FC3F7;
private static final int COL_HEADER     = 0xFF4FC3F7;
private static final int COL_TEXT       = 0xFFE0E0E0;
private static final int COL_NEAR       = 0xFFFF5252;
private static final int COL_MID        = 0xFFFFD54F;
private static final int COL_FAR        = 0xFF69F0AE;
private static final int COL_DIVIDER    = 0x404FC3F7;
private static final int COL_HIT_BG     = 0xC0180508;
private static final int COL_HIT_ACCENT = 0xFFFF5252;
private static final int COL_HIT_HEAD   = 0xFFFF8A80;
private static final int COL_HIT_ROW    = 0xFFFFAB91;

private static final int PAD = 5;
private static final int ACCENT_W = 2;

// ===== Кэш для HUD =====
private static final List<String> LINES = new ArrayList<>();
private static final List<Integer> ROW_COLORS = new ArrayList<>();
private static final List<String> HIT_LINES = new ArrayList<>();
private static final List<Integer> HIT_COLORS = new ArrayList<>();
private static int panelWidth = 0;
private static int hitWidth = 0;

// ===== Кэш масштаба =====
private static float lastScale = -1f;
private static int sPad = PAD;
private static int sAccentW = ACCENT_W;
private static int sLineH = 12;

// ===== Ударенные игроки: ник -> данные =====
private static final class Tracked {
    PlayerEntity player;
    long untilMs;
}
private static final Map<String, Tracked> ATTACKED = new LinkedHashMap<>();

// ===== Переиспользуемые буферы =====
private static final class Cand {
    PlayerEntity player;
    double sqDist;
    String name;
}
private static Cand[] cand = new Cand[32];
private static int candCount = 0;
private static final StringBuilder SB = new StringBuilder(64);

// ===== Признак «данные изменились» =====
private static float lastYaw = Float.NaN;
private static long lastWorldHash = Long.MIN_VALUE;
private static String lastSearch = null;
private static int lastMaxDisplay = -1;

@Override
public void onInitializeClient() {
    LOGGER.info("NearMod initialized");

    NearModConfig.load();

    openConfig = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "key.nearmod.settings", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, KeyBinding.Category.MISC));
    togglePanel = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "key.nearmod.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_H, KeyBinding.Category.MISC));

    ClientTickEvents.END_CLIENT_TICK.register(client -> {
        while (openConfig.wasPressed()) {
            client.setScreen(new NearModConfigScreen());
        }
        while (togglePanel.wasPressed()) {
            NearModConfig cfg = NearModConfig.get();
            cfg.panelVisible = !cfg.panelVisible;
            NearModConfig.save();
        }
        trackAttacked(client);
        updateCache(client);
    });

    HudElementRegistry.addLast(Identifier.of("nearmod", "panel"), (context, tickCounter) -> {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.options.hudHidden) return;
        NearModConfig cfg = NearModConfig.get();
        if (!cfg.panelVisible || LINES.isEmpty()) return;

        float s = Math.max(0.5f, Math.min(2.0f, cfg.panelScale));
        if (s != lastScale) {
            lastScale = s;
            sPad = Math.round(PAD * s);
            sAccentW = Math.round(ACCENT_W * s);
            sLineH = Math.round(12 * s);
        }

        int boxW = panelWidth + ACCENT_W + PAD * 2;
        int boxH = 14 + (LINES.size() - 1) * sLineH + sPad;

        // Жёсткие границы основной панели: не шире и не выше экрана
        int maxX = client.getWindow().getScaledWidth() - Math.round(boxW * s);
        int maxY = client.getWindow().getScaledHeight() - Math.round(boxH * s);
        if (cfg.panelX > maxX) cfg.panelX = Math.max(0, maxX);
        if (cfg.panelY > maxY) cfg.panelY = Math.max(0, maxY);

        context.getMatrices().pushMatrix();
        context.getMatrices().translate(cfg.panelX, cfg.panelY);
        context.getMatrices().scale(s, s);

        // ===== Основная панель =====
        context.fill(0, 0, boxW, boxH, COL_BG);
        context.fill(0, 0, boxW, 18, COL_BG_TOP);
        context.fill(0, 0, boxW, 1, COL_BORDER);
        context.fill(0, boxH - 1, boxW, boxH, COL_BORDER);
        context.fill(0, 0, 1, boxH, COL_BORDER);
        context.fill(boxW - 1, 0, boxW, boxH, COL_BORDER);
        context.fill(1, 1, 1 + ACCENT_W, boxH - 1, COL_ACCENT);

        int y = 4;
        for (int i = 0, n = LINES.size(); i < n; i++) {
            context.drawText(client.textRenderer, LINES.get(i), ACCENT_W + PAD, y, ROW_COLORS.get(i), true);
            y += 12;
            if (i == 0) {
                context.fill(1, y, boxW - 1, y + 1, COL_DIVIDER);
                y += 3;
            }
        }
        context.getMatrices().popMatrix();

        // ===== Красный блок — на СВОЕЙ отдельной позиции =====
        if (!HIT_LINES.isEmpty()) {
            int hw = hitWidth + ACCENT_W + PAD * 2;
            int hh = HIT_LINES.size() * sLineH + sPad;
            int hMaxX = client.getWindow().getScaledWidth() - Math.round(hw * s);
            int hMaxY = client.getWindow().getScaledHeight() - Math.round(hh * s);
            if (cfg.hitX > hMaxX) cfg.hitX = Math.max(0, hMaxX);
            if (cfg.hitY > hMaxY) cfg.hitY = Math.max(0, hMaxY);

            context.getMatrices().pushMatrix();
            context.getMatrices().translate(cfg.hitX, cfg.hitY);
            context.getMatrices().scale(s, s);

            context.fill(0, 0, hw, hh, COL_HIT_BG);
            context.fill(0, 0, hw, 1, COL_BORDER);
            context.fill(0, hh - 1, hw, hh, COL_BORDER);
            context.fill(hw - 1, 0, hw, hh, COL_BORDER);
            context.fill(0, 0, ACCENT_W, hh, COL_HIT_ACCENT);

            int yy = 4;
            for (int i = 0, n = HIT_LINES.size(); i < n; i++) {
                context.drawText(client.textRenderer, HIT_LINES.get(i), ACCENT_W + PAD, yy, HIT_COLORS.get(i), true);
                yy += 12;
            }
            context.getMatrices().popMatrix();
        }
    });
}

// Запоминаем того, кого ударил игрок (держим 30 секунд, максимум 3)
private static void trackAttacked(MinecraftClient client) {
    if (client.world == null || client.player == null) {
        if (!ATTACKED.isEmpty()) ATTACKED.clear();
        return;
    }
    LivingEntity le = client.player.getAttacking();
    if (le instanceof PlayerEntity pe && pe != client.player) {
        String n = pe.getName().getString();
        Tracked t = ATTACKED.get(n);
        if (t == null) {
            t = new Tracked();
            t.player = pe;
            ATTACKED.put(n, t);
            while (ATTACKED.size() > MAX_HIT) {
                String oldest = ATTACKED.keySet().iterator().next();
                ATTACKED.remove(oldest);
            }
        }
        t.untilMs = System.currentTimeMillis() + HOLD_MS;
        t.player = pe;
    }
    long now = System.currentTimeMillis();
    Iterator<Tracked> it = ATTACKED.values().iterator();
    while (it.hasNext()) {
        Tracked t = it.next();
        if (now > t.untilMs || t.player == null || t.player.isRemoved()) it.remove();
    }
}

private static void updateCache(MinecraftClient client) {
    if (!NearModConfig.get().panelVisible || client.world == null || client.player == null) {
        if (!LINES.isEmpty()) {
            LINES.clear(); ROW_COLORS.clear();
            HIT_LINES.clear(); HIT_COLORS.clear();
            panelWidth = 0; hitWidth = 0;
        }
        lastWorldHash = Long.MIN_VALUE;
        return;
    }

    var players = client.world.getPlayers();

    NearModConfig cfg = NearModConfig.get();
    String search = cfg.searchNick.trim().toLowerCase();

    if (players.size() <= 1) {
        if (!LINES.isEmpty()) {
            LINES.clear();
            ROW_COLORS.clear();
            LINES.add("NearMod");
            ROW_COLORS.add(COL_HEADER);
            LINES.add("Игроков рядом нет (всего видно: 0)");
            ROW_COLORS.add(COL_TEXT);
            panelWidth = client.textRenderer.getWidth(LINES.get(1));
            HIT_LINES.clear();
            HIT_COLORS.clear();
            hitWidth = 0;
        }
        lastWorldHash = 17;
        lastSearch = search;
        lastMaxDisplay = cfg.maxDisplay;
        lastYaw = client.player.getYaw();
        return;
    }

    long hash = 17;
    for (int i = 0, n = players.size(); i < n; i++) {
        PlayerEntity p = players.get(i);
        hash = hash * 31 + Double.hashCode(p.getX());
        hash = hash * 31 + Double.hashCode(p.getY());
        hash = hash * 31 + Double.hashCode(p.getZ());
    }

    if (hash == lastWorldHash
            && client.player.getYaw() == lastYaw
            && search.equals(lastSearch)
            && cfg.maxDisplay == lastMaxDisplay) {
        return;
    }
    lastWorldHash = hash;
    lastYaw = client.player.getYaw();
    lastSearch = search;
    lastMaxDisplay = cfg.maxDisplay;

    candCount = 0;
    int visible = players.size() - 1;
    boolean filterByNick = !search.isEmpty();
    for (int i = 0, n = players.size(); i < n; i++) {
        PlayerEntity target = players.get(i);
        if (target == client.player) continue;
        double sq = client.player.squaredDistanceTo(target);
        if (sq > MAX_RADIUS_SQ) continue;
        String name = target.getName().getString();
        if (filterByNick && !containsIgnoreCase(name, search)) continue;
        if (candCount == cand.length) growCand();
        Cand c = cand[candCount];
        if (c == null) { c = new Cand(); cand[candCount] = c; }
        candCount++;
        c.player = target;
        c.sqDist = sq;
        c.name = name;
    }

    for (int i = 1; i < candCount; i++) {
        Cand key = cand[i];
        int j = i - 1;
        while (j >= 0 && cand[j].sqDist > key.sqDist) {
            cand[j + 1] = cand[j];
            j--;
        }
        cand[j + 1] = key;
    }

    LINES.clear();
    ROW_COLORS.clear();
    LINES.add("NearMod");
    ROW_COLORS.add(COL_HEADER);

    if (candCount == 0) {
        LINES.add(search.isEmpty()
                ? "Игроков рядом нет (всего видно: " + visible + ")"
                : "Поиск '" + search + "': никого не найдено");
        ROW_COLORS.add(COL_TEXT);
    } else {
        int shown = Math.min(candCount, Math.max(1, cfg.maxDisplay));
        for (int i = 0; i < shown; i++) {
            Cand c = cand[i];
            int m = (int) Math.sqrt(c.sqDist + 0.5);
            SB.setLength(0);
            SB.append(arrowFor(relAngle(client, c.player)))
              .append(' ').append(c.name)
              .append(" · ").append(m).append(" м");
            String line = truncate(client, SB.toString(), MAX_LINE_W);
            LINES.add(line);
            ROW_COLORS.add(colorFor(m));
        }
    }

    // Красный блок: максимум 3 строки, ширина обрезается по границе
    HIT_LINES.clear();
    HIT_COLORS.clear();
    hitWidth = 0;
    if (!ATTACKED.isEmpty()) {
        String head = "⚔ Ударенные";
        head = truncate(client, head, MAX_HIT_W);
        HIT_LINES.add(head);
        HIT_COLORS.add(COL_HIT_HEAD);
        hitWidth = client.textRenderer.getWidth(head);
        int count = 0;
        for (Map.Entry<String, Tracked> e : ATTACKED.entrySet()) {
            if (count >= MAX_HIT) break;
            PlayerEntity pe = e.getValue().player;
            if (pe.isRemoved()) continue;
            SB.setLength(0);
            SB.append(e.getKey())
              .append(' ')
              .append((int) client.player.distanceTo(pe))
              .append(" м");
            String line = truncate(client, SB.toString(), MAX_HIT_W);
            HIT_LINES.add(line);
            HIT_COLORS.add(COL_HIT_ROW);
            int lw = client.textRenderer.getWidth(line);
            if (lw > hitWidth) hitWidth = lw;
            count++;
        }
    }

    int pw = client.textRenderer.getWidth("NearMod");
    for (int i = 0, n = LINES.size(); i < n; i++) {
        int lw = client.textRenderer.getWidth(LINES.get(i));
        if (lw > pw) pw = lw;
    }
    panelWidth = pw;
}

// Обрезка строки под жёсткую ширину с многоточием
private static String truncate(MinecraftClient client, String s, int maxW) {
    if (client.textRenderer.getWidth(s) <= maxW) return s;
    SB.setLength(0);
    SB.append(s);
    while (SB.length() > 1 && client.textRenderer.getWidth(SB.toString() + "…") > maxW) {
        SB.setLength(SB.length() - 1);
    }
    return SB.append("…").toString();
}

private static int colorFor(int meters) {
    return meters <= 20 ? COL_NEAR : (meters <= 50 ? COL_MID : COL_FAR);
}

private static boolean containsIgnoreCase(String s, String part) {
    int pl = part.length();
    if (pl == 0) return true;
    int last = s.length() - pl;
    for (int i = 0; i <= last; i++) {
        if (s.regionMatches(true, i, part, 0, pl)) return true;
    }
    return false;
}

private static void growCand() {
    Cand[] next = new Cand[cand.length * 2];
    System.arraycopy(cand, 0, next, 0, cand.length);
    cand = next;
}

private static double relAngle(MinecraftClient client, PlayerEntity target) {
    double dx = target.getX() - client.player.getX();
    double dz = target.getZ() - client.player.getZ();
    double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
    double rel = targetYaw - client.player.getYaw();
    return ((rel % 360) + 540) % 360 - 180;
}

private static String arrowFor(double rel) {
    String[] arrows = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};
    int idx = (int) (rel / 45.0 + (rel >= 0 ? 0.5 : -0.5));
    idx = ((idx % 8) + 8) % 8;
    return arrows[idx];
}
}
