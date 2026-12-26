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
import net.minecraft.text.Text;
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
private static final int MAX_HIT = 3;         // максимум ников в красном блоке
private static final int MAX_ROWS = 10;       // ровно столько ников вмещает рамка
private static final int MAX_LINE_W = 150;    // граница ширины панели, px
private static final int MAX_HIT_W = 120;     // граница ширины красного блока, px
private static KeyBinding openConfig;
private static KeyBinding togglePanel;

// ===== Палитра =====
private static final int COL_BG       = 0xA0101018; // фон панели
private static final int COL_HEADER   = 0xFF4FC3F7; // заголовок — голубой
private static final int COL_TEXT     = 0xFFE0E0E0; // обычный текст
private static final int COL_NEAR     = 0xFFFF5252; // ближе 20 м — красный
private static final int COL_MID      = 0xFFFFD54F; // 20–50 м — жёлтый
private static final int COL_FAR      = 0xFF69F0AE; // дальше 50 м — зелёный
private static final int COL_HIT_BG   = 0xA0180508; // фон красного блока
private static final int COL_HIT_HEAD = 0xFFFF8A80;
private static final int COL_HIT_ROW  = 0xFFFFAB91;

private static final int PAD = 4; // внутренний отступ

// ===== Кэш для HUD: в кадре — один fill на блок и готовый текст без тени =====
private static final List<Text> LINES = new ArrayList<>();
private static final List<Integer> ROW_COLORS = new ArrayList<>();
private static final List<Text> HIT_LINES = new ArrayList<>();
private static final List<Integer> HIT_COLORS = new ArrayList<>();
private static int panelWidth = 0;
private static int hitWidth = 0;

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
        int scaledW = Math.round(panelWidth * s) + PAD * 2 + 4;
        int scaledH = Math.round((LINES.size() * 12 + PAD) * s) + 4;

        // Рамка всегда в границах экрана
        int maxX = client.getWindow().getScaledWidth() - scaledW;
        int maxY = client.getWindow().getScaledHeight() - scaledH;
        if (cfg.panelX > maxX) cfg.panelX = Math.max(0, maxX);
        if (cfg.panelY > maxY) cfg.panelY = Math.max(0, maxY);

        context.getMatrices().pushMatrix();
        context.getMatrices().translate(cfg.panelX, cfg.panelY);
        context.getMatrices().scale(s, s);

        // Фон: высота считается из тех же чисел, что и отрисовка строк — текст не вылезает
        int innerW = panelWidth + 8;
        int innerH = LINES.size() * 12 + PAD;
        context.fill(0, 0, innerW, innerH, COL_BG);

        int y = 3;
        for (int i = 0, n = LINES.size(); i < n; i++) {
            context.drawText(client.textRenderer, LINES.get(i), 4, y, ROW_COLORS.get(i), false);
            y += 12;
        }
        context.getMatrices().popMatrix();

        // ===== Красный блок — на своей отдельной позиции =====
        if (!HIT_LINES.isEmpty()) {
            int hw = hitWidth + 8;
            int hh = HIT_LINES.size() * 12 + PAD;
            int hMaxX = client.getWindow().getScaledWidth() - Math.round(hw * s) - 4;
            int hMaxY = client.getWindow().getScaledHeight() - Math.round(hh * s) - 4;
            if (cfg.hitX > hMaxX) cfg.hitX = Math.max(0, hMaxX);
            if (cfg.hitY > hMaxY) cfg.hitY = Math.max(0, hMaxY);

            context.getMatrices().pushMatrix();
            context.getMatrices().translate(cfg.hitX, cfg.hitY);
            context.getMatrices().scale(s, s);

            context.fill(0, 0, hw, hh, COL_HIT_BG);
            int yy = 3;
            for (int i = 0, n = HIT_LINES.size(); i < n; i++) {
                context.drawText(client.textRenderer, HIT_LINES.get(i), 4, yy, HIT_COLORS.get(i), false);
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
        if (LINES.size() != 2) {
            LINES.clear();
            ROW_COLORS.clear();
            LINES.add(Text.literal("NearMod"));
            ROW_COLORS.add(COL_HEADER);
            LINES.add(Text.literal("Игроков рядом нет (всего видно: 0)"));
            ROW_COLORS.add(COL_TEXT);
            panelWidth = client.textRenderer.getWidth("Игроков рядом нет (всего видно: 0)");
            HIT_LINES.clear();
            HIT_COLORS.clear();
            hitWidth = 0;
        }
        lastWorldHash = 17;
        lastSearch = search;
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
            && search.equals(lastSearch)) {
        return; // ничего не изменилось — кэш уже правильный
    }
    lastWorldHash = hash;
    lastYaw = client.player.getYaw();
    lastSearch = search;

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
    LINES.add(Text.literal("NearMod"));
    ROW_COLORS.add(COL_HEADER);

    if (candCount == 0) {
        LINES.add(Text.literal(search.isEmpty()
                ? "Игроков рядом нет (всего видно: " + visible + ")"
                : "Поиск '" + search + "': никого не найдено"));
        ROW_COLORS.add(COL_TEXT);
    } else {
        // Ровно до 10 ников, сколько бы ни было в настройках
        int shown = Math.min(candCount, MAX_ROWS);
        for (int i = 0; i < shown; i++) {
            Cand c = cand[i];
            int m = (int) Math.sqrt(c.sqDist + 0.5);
            SB.setLength(0);
            SB.append(arrowFor(relAngle(client, c.player)))
              .append(' ').append(c.name)
              .append(' ').append(m).append(" м");
            String line = truncate(client, SB.toString(), MAX_LINE_W);
            LINES.add(Text.literal(line));
            ROW_COLORS.add(colorFor(m));
        }
    }

    // Красный блок: максимум 3 строки
    HIT_LINES.clear();
    HIT_COLORS.clear();
    hitWidth = 0;
    if (!ATTACKED.isEmpty()) {
        String head = truncate(client, "⚔ Ударенные", MAX_HIT_W);
        HIT_LINES.add(Text.literal(head));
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
            HIT_LINES.add(Text.literal(line));
            HIT_COLORS.add(COL_HIT_ROW);
            int lw = client.textRenderer.getWidth(line);
            if (lw > hitWidth) hitWidth = lw;
            count++;
        }
    }

    int pw = client.textRenderer.getWidth("NearMod");
    for (int i = 0, n = LINES.size(); i < n; i++) {
        int lw = client.textRenderer.getWidth(LINES.get(i).getString());
        if (lw > pw) pw = lw;
    }
    panelWidth = pw;
}

private static int colorFor(int meters) {
    return meters <= 20 ? COL_NEAR : (meters <= 50 ? COL_MID : COL_FAR);
}

// Обрезка строки под ширину с многоточием
private static String truncate(MinecraftClient client, String s, int maxW) {
    if (client.textRenderer.getWidth(s) <= maxW) return s;
    SB.setLength(0);
    SB.append(s);
    while (SB.length() > 1 && client.textRenderer.getWidth(SB.toString() + "…") > maxW) {
        SB.setLength(SB.length() - 1);
    }
    return SB.append("…").toString();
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
