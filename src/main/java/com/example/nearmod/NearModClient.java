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
private static final long HOLD_MS = 30_000; // сколько держать ударенного: 30 секунд
private static final int MAX_HIT = 5;       // максимум ников в красном блоке
private static KeyBinding openConfig;
private static KeyBinding togglePanel;

// ===== Палитра (ARGB) =====
private static final int COL_BG        = 0xC0101018; // плотный тёмный фон
private static final int COL_BG_TOP    = 0xC01A1A2E; // подложка заголовка — чуть светлее и с синевой
private static final int COL_BORDER    = 0x508090C0; // тонкая сине-серая рамка
private static final int COL_ACCENT    = 0xFF4FC3F7; // голубая акцентная полоса слева
private static final int COL_HEADER    = 0xFF4FC3F7; // заголовок — как акцент
private static final int COL_TEXT      = 0xFFE0E0E0; // основной текст — мягкий белый
private static final int COL_NEAR      = 0xFFFF5252; // ближе 20 м — красный
private static final int COL_MID       = 0xFFFFD54F; // 20–50 м — янтарный
private static final int COL_FAR       = 0xFF69F0AE; // дальше 50 м — мятный
private static final int COL_DIVIDER   = 0x404FC3F7; // разделительная линия — полупрозрачный акцент
private static final int COL_HIT_BG    = 0xC0180508; // фон красного блока — тёмно-бордовый
private static final int COL_HIT_ACCENT= 0xFFFF5252; // акцентная полоса красного блока
private static final int COL_HIT_HEAD  = 0xFFFF8A80; // заголовок красного блока
private static final int COL_HIT_ROW   = 0xFFFFAB91; // ники ударенных — тёплый светлый

private static final int PAD = 5;  // внутренний отступ
private static final int ACCENT_W = 2; // ширина акцентной полосы

// ===== Кэш для HUD: в кадре только отрисовка готовых строк и цветов =====
private static final List<String> LINES = new ArrayList<>();
private static final List<Integer> ROW_COLORS = new ArrayList<>();
private static final List<String> HIT_LINES = new ArrayList<>();
private static final List<Integer> HIT_COLORS = new ArrayList<>();
private static int panelWidth = 0;   // ширина текста панели
private static int hitWidth = 0;     // ширина текста красного блока

// ===== Кэш масштаба: пересчитывается только при смене масштаба =====
private static float lastScale = -1f;
private static int sPad = PAD;
private static int sAccentW = ACCENT_W;
private static int sLineH = 12;
private static int sHeadH = 14;      // высота полосы заголовка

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

        // Масштаб изменился — пересчитали один раз, дальше кадр берёт готовые числа
        float s = Math.max(0.5f, Math.min(2.0f, cfg.panelScale));
        if (s != lastScale) {
            lastScale = s;
            sPad = Math.round(PAD * s);
            sAccentW = Math.round(ACCENT_W * s);
            sLineH = Math.round(12 * s);
            sHeadH = Math.round(14 * s);
        }

        int pw = Math.round((panelWidth + ACCENT_W + PAD * 2) * s) + 1; // +1 на рамку
        int bodyH = sHeadH + (LINES.size() - 1) * sLineH + sPad;
        int hitH = HIT_LINES.isEmpty() ? 0 : HIT_LINES.size() * sLineH + sPad;
        int totalBody = bodyH + (hitH > 0 ? sPad + hitH : 0);
        int totalH = Math.round(totalBody * s) + 1;

        // Держим панель в границах экрана (если поменялось разрешение)
        int maxX = client.getWindow().getScaledWidth() - pw;
        int maxY = client.getWindow().getScaledHeight() - totalH;
        if (cfg.panelX > maxX) cfg.panelX = Math.max(0, maxX);
        if (cfg.panelY > maxY) cfg.panelY = Math.max(0, maxY);
        int x0 = cfg.panelX;
        int y0 = cfg.panelY;

        context.getMatrices().pushMatrix();
        context.getMatrices().translate(x0, y0);
        context.getMatrices().scale(s, s);

        int boxW = panelWidth + ACCENT_W + PAD * 2;

        // ===== Фон одним пятном на всю высоту =====
        context.fill(0, 0, boxW, totalBody, COL_BG);
        // Полоса-подложка под заголовком — визуально отделяет шапку
        context.fill(0, 0, boxW, 14 + 4, COL_BG_TOP);
        // Рамка по контуру всего блока
        context.fill(0, 0, boxW, 1, COL_BORDER);
        context.fill(0, totalBody - 1, boxW, totalBody, COL_BORDER);
        context.fill(0, 0, 1, totalBody, COL_BORDER);
        context.fill(boxW - 1, 0, boxW, totalBody, COL_BORDER);
        // Акцентная полоса слева — на всю высоту
        context.fill(1, 1, 1 + ACCENT_W, totalBody - 1, COL_ACCENT);

        // ===== Текст: заголовок и строки =====
        int y = 4;
        for (int i = 0, n = LINES.size(); i < n; i++) {
            context.drawText(client.textRenderer, LINES.get(i), ACCENT_W + PAD, y, ROW_COLORS.get(i), true);
            y += 12;
            if (i == 0) {
                context.fill(1, y, boxW - 1, y + 1, COL_DIVIDER);
                y += 3;
            }
        }

        // ===== Красный блок с ударенными — ниже, со своей акцентной полосой =====
        if (hitH > 0) {
            int hy = bodyH + PAD;
            int hw = hitWidth + ACCENT_W + PAD * 2;
            context.fill(0, hy, hw, hy + hitH, COL_HIT_BG);
            context.fill(0, hy, hw, hy + 1, COL_BORDER);
            context.fill(0, hy + hitH - 1, hw, hy + hitH, COL_BORDER);
            context.fill(hw - 1, hy, hw, hy + hitH, COL_BORDER);
            context.fill(0, hy, ACCENT_W, hy + hitH, COL_HIT_ACCENT);
            int yy = hy + 4;
            for (int i = 0, n = HIT_LINES.size(); i < n; i++) {
                context.drawText(client.textRenderer, HIT_LINES.get(i), ACCENT_W + PAD, yy, HIT_COLORS.get(i), true);
                yy += 12;
            }
        }

        context.getMatrices().popMatrix();
    });
}

// Запоминаем того, кого ударил игрок (мы держим цель 30 секунд)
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
    // Чистка просроченных через итератор — без лямбды каждый тик
    long now = System.currentTimeMillis();
    Iterator<Tracked> it = ATTACKED.values().iterator();
    while (it.hasNext()) {
        Tracked t = it.next();
        if (now > t.untilMs || t.player == null || t.player.isRemoved()) it.remove();
    }
}

private static void updateCache(MinecraftClient client) {
    // Панель скрыта — ноль работы: ни хэша, ни списков, ни сортировки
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

    // Нет игроков, кроме нас — досрочный выход без пересчёта кэша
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
        lastWorldHash = 17; // хэш пустого списка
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
        return; // ничего не изменилось — кэш уже правильный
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

    // Сортировка вставками по квадрату расстояния — без sqrt и без аллокаций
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
            LINES.add(SB.toString());
            ROW_COLORS.add(colorFor(m));
        }
    }

    // Красный блок: заголовок + ударенные, ширины считаются здесь, не в кадре
    HIT_LINES.clear();
    HIT_COLORS.clear();
    hitWidth = 0;
    if (!ATTACKED.isEmpty()) {
        String head = "⚔ Ударенные";
        HIT_LINES.add(head);
        HIT_COLORS.add(COL_HIT_HEAD);
        hitWidth = client.textRenderer.getWidth(head);
        for (Map.Entry<String, Tracked> e : ATTACKED.entrySet()) {
            PlayerEntity pe = e.getValue().player;
            if (pe.isRemoved()) continue;
            SB.setLength(0);
            SB.append(e.getKey())
              .append(' ')
              .append((int) client.player.distanceTo(pe))
              .append(" м");
            String line = SB.toString();
            HIT_LINES.add(line);
            HIT_COLORS.add(COL_HIT_ROW);
            int lw = client.textRenderer.getWidth(line);
            if (lw > hitWidth) hitWidth = lw;
        }
    }

    int pw = client.textRenderer.getWidth("NearMod");
    for (int i = 0, n = LINES.size(); i < n; i++) {
        int lw = client.textRenderer.getWidth(LINES.get(i));
        if (lw > pw) pw = lw;
    }
    panelWidth = pw;
}

private static int colorFor(int meters) {
    return meters <= 20 ? COL_NEAR : (meters <= 50 ? COL_MID : COL_FAR);
}

// Поиск подстроки без создания строки в нижнем регистре — сравнение прямо по символам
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
