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
private static final double MAX_RADIUS_SQ = 100.0 * 100.0;
private static KeyBinding openConfig;
private static KeyBinding togglePanel;

// ===== Кэш для HUD =====
private static final List<String> LINES = new ArrayList<>();
private static int panelWidth = 0;

// ===== Переиспользуемые буферы =====
private static final class Cand {
    PlayerEntity player;
    double sqDist;
    String name;
}
private static Cand[] cand = new Cand[32];
private static int candCount = 0;
private static final StringBuilder SB = new StringBuilder(64);

// ===== Перетаскивание =====
private static boolean dragging = false;
private static int grabDX = 0, grabDY = 0;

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
        updateCache(client);
    });

    HudElementRegistry.addLast(Identifier.of("nearmod", "panel"), (context, tickCounter) -> {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.options.hudHidden) return;
        NearModConfig cfg = NearModConfig.get();
        if (!cfg.panelVisible || LINES.isEmpty()) return;

        float s = Math.max(0.5f, Math.min(2.0f, cfg.panelScale));
        int pad = Math.round(4 * s);
        int lineH = Math.round(12 * s);
        int w = Math.round(panelWidth * s) + pad * 2;
        int h = LINES.size() * lineH + pad;

        // Держим панель в границах экрана (если поменялось разрешение)
        int maxX = client.getWindow().getScaledWidth() - w;
        int maxY = client.getWindow().getScaledHeight() - h;
        if (cfg.panelX > maxX) cfg.panelX = Math.max(0, maxX);
        if (cfg.panelY > maxY) cfg.panelY = Math.max(0, maxY);

        handleDrag(client, cfg, w, h);
        int x0 = cfg.panelX;
        int y0 = cfg.panelY;

        context.getMatrices().pushMatrix();
        context.getMatrices().translate(x0, y0);
        context.getMatrices().scale(s, s);

        context.fill(0, 0, panelWidth + 8, LINES.size() * 12 + 4, 0x90000000);
        int y = 4;
        for (int i = 0, n = LINES.size(); i < n; i++) {
            context.drawText(client.textRenderer, LINES.get(i), 4, y, 0xFFFFFFFF, true);
            y += 12;
        }
        context.getMatrices().popMatrix();
    });
}

private static void handleDrag(MinecraftClient client, NearModConfig cfg, int w, int h) {
    // В открытых меню перетаскивание не работает
    if (client.mouse == null || client.currentScreen != null) {
        if (dragging) { dragging = false; NearModConfig.save(); }
        return;
    }
    double mx = client.mouse.getX();
    double my = client.mouse.getY();
    boolean over = mx >= cfg.panelX && mx <= cfg.panelX + w
            && my >= cfg.panelY && my <= cfg.panelY + h;
    // Правильное имя метода в Yarn — wasLeftButtonClicked()
    boolean pressed = client.mouse.wasLeftButtonClicked();

    if (over && pressed && !dragging) {
        dragging = true;
        grabDX = (int) (mx - cfg.panelX);
        grabDY = (int) (my - cfg.panelY);
    } else if (dragging && !pressed) {
        dragging = false;
        NearModConfig.save(); // сохраняем позицию при отпускании
    }

    if (dragging) {
        int maxX = client.getWindow().getScaledWidth() - w;
        int maxY = client.getWindow().getScaledHeight() - h;
        cfg.panelX = Math.max(0, Math.min((int) (mx - grabDX), maxX));
        cfg.panelY = Math.max(0, Math.min((int) (my - grabDY), maxY));
    }
}

private static void updateCache(MinecraftClient client) {
    if (client.world == null || client.player == null) {
        if (!LINES.isEmpty()) { LINES.clear(); panelWidth = 0; }
        lastWorldHash = Long.MIN_VALUE;
        return;
    }

    // getPlayers() возвращает List<AbstractClientPlayerEntity> — поэтому var
    var players = client.world.getPlayers();

    NearModConfig cfg = NearModConfig.get();
    String search = cfg.searchNick.trim().toLowerCase();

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
        if (filterByNick && !name.toLowerCase().contains(search)) continue;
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
    if (candCount == 0) {
        LINES.add("NearMod");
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

    int pw = 0;
    for (int i = 0, n = LINES.size(); i < n; i++) {
        int lw = client.textRenderer.getWidth(LINES.get(i));
        if (lw > pw) pw = lw;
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
