package com.example.nearmod;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

public class NearModClient implements ClientModInitializer {
public static final Logger LOGGER = LoggerFactory.getLogger("NearMod");
private static final double MAX_RADIUS_SQ = 100.0 * 100.0; // радиус в квадратах — без sqrt
private static KeyBinding openConfig;

// ===== Кэш для HUD: в кадре только отрисовка готовых строк =====
private static final List<String> LINES = new ArrayList<>();
private static int panelWidth = 0;

// ===== Переиспользуемые буферы: ноль аллокаций в тике =====
private static final class Cand {
    PlayerEntity player;
    double sqDist;
    String name;
    String nameLower;
}
private static Cand[] cand = new Cand[32];
private static int candCount = 0;

private static final StringBuilder SB = new StringBuilder(64);

// ===== Признак «данные изменились»: пересобираем кэш только при изменениях =====
private static float lastYaw = Float.NaN;
private static long lastWorldHash = Long.MIN_VALUE;
private static String lastSearch = null;
private static int lastMaxDisplay = -1;

@Override
public void onInitializeClient() {
    LOGGER.info("NearMod v4 optimized initialized");

    NearModConfig.load();

    openConfig = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "key.nearmod.settings", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, KeyBinding.Category.MISC));

    // Логика — 20 раз в секунду, и то с пропуском, если ничего не изменилось
    ClientTickEvents.END_CLIENT_TICK.register(client -> {
        while (openConfig.wasPressed()) {
            client.setScreen(new NearModConfigScreen());
        }
        updateCache(client);
    });

    // Рендер — только рисование закэшированных строк, без единого вычисления
    HudElementRegistry.addLast(Identifier.of("nearmod", "panel"), (context, tickCounter) -> {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || LINES.isEmpty()) return;
        if (client.options.hudHidden) return;

        int x0 = 5, y0 = 5, pad = 4;
        context.fill(x0, y0, x0 + panelWidth + pad * 2, y0 + LINES.size() * 12 + pad, 0x90000000);

        int y = y0 + pad;
        for (int i = 0, n = LINES.size(); i < n; i++) {
            context.drawText(client.textRenderer, LINES.get(i), x0 + pad, y, 0xFFFFFFFF, true);
            y += 12;
        }
    });
}

private static void updateCache(MinecraftClient client) {
    if (client.world == null || client.player == null) {
        if (!LINES.isEmpty()) { LINES.clear(); panelWidth = 0; }
        lastWorldHash = Long.MIN_VALUE;
        return;
    }

    NearModConfig cfg = NearModConfig.get();
    String search = cfg.searchNick.trim().toLowerCase();

    // Хэш позиций всех игроков мира (включая себя). Если он не менялся,
    // камера не повернулась и настройки прежние — кэш актуален, выходим даром.
    long hash = 17;
    List<PlayerEntity> players = client.world.getPlayers();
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

    // Сбор кандидатов в переиспользуемый массив, сравнение по квадрату расстояния
    candCount = 0;
    int visible = players.size() - 1;
    boolean filterByNick = !search.isEmpty();
    for (int i = 0, n = players.size(); i < n; i++) {
        PlayerEntity target = players.get(i);
        if (target == client.player) continue;
        double sq = client.player.squaredDistanceTo(target);
        if (sq > MAX_RADIUS_SQ) continue;
        String name = target.getName().getString();
        if (filterByNick && !name.toLowerCase().contains(search)) continue;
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
        LINES.add("NearMod v4");
        LINES.add(search.isEmpty()
                ? "Игроков рядом нет (всего видно: " + Math.max(0, visible) + ")"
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
              .append((int) Math.round(Math.sqrt(c.sqDist)))
              .append(" м");
            LINES.add(SB.toString());
        }
    }

    // Ширина панели считается тоже только здесь, а не в кадре
    int pw = 0;
    for (int i = 0, n = LINES.size(); i < n; i++) {
        int w = client.textRenderer.getWidth(LINES.get(i));
        if (w > pw) pw = w;
    }
    panelWidth = pw;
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
    int idx = (int) Math.round(rel / 45.0);
    idx = ((idx % 8) + 8) % 8;
    return arrows[idx];
}
}
