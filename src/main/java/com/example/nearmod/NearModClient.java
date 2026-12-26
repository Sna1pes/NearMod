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

// ===== Кэш для HUD =====
private static final List<String> LINES = new ArrayList<>();
private static final List<String> HIT_LINES = new ArrayList<>();
private static int panelWidth = 0;
private static int hitWidth = 0;      // ширина красного блока — считается в кэше, не в кадре

// ===== Кэш масштаба: пересчитывается только при смене масштаба =====
private static float lastScale = -1f;
private static int sPad = 4;          // паддинг в масштабе
private static int sLineH = 12;       // высота строки в масштабе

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
            sPad = Math.round(4 * s);
            sLineH = Math.round(12 * s);
        }

        int w = Math.round(panelWidth * s) + sPad * 2;
        int h = LINES.size() * sLineH + sPad;

        // Держим панель в границах экрана (если поменялось разрешение)
        int maxX = client.getWindow().getScaledWidth() - w;
        int maxY = client.getWindow().getScaledHeight() - h;
        if (cfg.panelX > maxX) cfg.panelX = Math.max(0, maxX);
        if (cfg.panelY > maxY) cfg.panelY = Math.max(0, maxY);
        int x0 = cfg.panelX;
        int y0 = cfg.panelY;

        context.getMatrices().pushMatrix();
        context.getMatrices().translate(x0, y0);
        context.getMatrices().scale(s, s);

        // Основная панель
        context.fill(0, 0, panelWidth + 8, LINES.size() * 12 + 4, 0x90000000);
        int y = 4;
        for (int i = 0, n = LINES.size(); i < n; i++) {
            context.drawText(client.textRenderer, LINES.get(i), 4, y, 0xFFFFFFFF, true);
            y += 12;
        }

        // Красный блок с ударенными: ширина уже закэширована, в кадре только отрисовка
        if (!HIT_LINES.isEmpty()) {
            int hy = LINES.size() * 12 + 4 + 4;
            context.fill(0, hy, hitWidth + 8, hy + HIT_LINES.size() * 12 + 4, 0x90400000);
            int yy = hy + 4;
            for (int i = 0, n = HIT_LINES.size(); i < n; i++) {
                // Красный текст — альфа FF обязательна
                context.drawText(client.textRenderer, HIT_LINES.get(i), 4, yy, 0xFFFF4040, true);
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
        String n = pe.getName().getString(); // надёжный способ, проверен зелёными сборками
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
        if (!LINES.isEmpty()) { LINES.clear(); HIT_LINES.clear(); panelWidth = 0; hitWidth = 0; }
        lastWorldHash = Long.MIN_VALUE;
        return;
    }

    var players = client.world.getPlayers();

    NearModConfig cfg = NearModConfig.get();
    String search = cfg.searchNick.trim().toLowerCase();

    // Нет игроков, кроме нас — можно выйти досрочно, хэш считать не из чего
    if (players.size() <= 1) {
        if (!LINES.isEmpty()) {
            LINES.clear();
            LINES.add("NearMod");
            LINES.add("Игроков рядом нет (всего видно: 0)");
            panelWidth = client.textRenderer.getWidth(LINES.get(1));
            HIT_LINES.clear();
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
    if (candCount == 0) {
        LINES.add("NearMod");
        LINES.add(search.isEmpty()
                ? "Игроков рядом нет (всего видно: " + visible + ")"
                : "Поиск '" + search + "': никого не найдено");
    } else {
        int shown = Math.min(candCount, Math.max(1, cfg.maxDisplay));
        for (int i = 0; i < shown; i++) {
            Cand c = cand[i];
            SB.setLength(0);
            SB.append(arrowFor(relAngle(client, c.player)))
              .append(' ')
              .append(c.name)
              .append(' ')
              .append((int) Math.sqrt(c.sqDist + 0.5))
              .append(" м");
            LINES.add(SB.toString());
        }
    }

    // Красный список ударенных + ширина блока считаются здесь, а не в кадре
    HIT_LINES.clear();
    hitWidth = 0;
    for (Map.Entry<String, Tracked> e : ATTACKED.entrySet()) {
        PlayerEntity pe = e.getValue().player;
        if (pe.isRemoved()) continue;
        SB.setLength(0);
        SB.append("⚔ ").append(e.getKey())
          .append(' ')
          .append((int) client.player.distanceTo(pe))
          .append(" м");
        String line = SB.toString();
        HIT_LINES.add(line);
        int lw = client.textRenderer.getWidth(line);
        if (lw > hitWidth) hitWidth = lw;
    }

    int pw = 0;
    for (int i = 0, n = LINES.size(); i < n; i++) {
        int lw = client.textRenderer.getWidth(LINES.get(i));
        if (lw > pw) pw = lw;
    }
    panelWidth = pw;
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
