package com.example.nearmod;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class NearModClient implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("NearMod");
    private static final double MAX_RADIUS_SQ = 100.0 * 100.0;
    private static final int MAX_HIT = 3;         // максимум ников в красном блоке
    private static final int MAX_LINE_W = 150;    // граница ширины панели, px
    private static final int MAX_HIT_W = 120;     // граница ширины красного блока, px
    private static final int REBUILD_EVERY = 10;  // пересборка раз в 10 тиков (2 раза в секунду)
    private static KeyBinding openConfig;
    private static KeyBinding togglePanel;

    // ===== Палитра =====
    private static final int COL_BG       = 0xA0101018;
    private static final int COL_HEADER   = 0xFF4FC3F7;
    private static final int COL_TEXT     = 0xFFE0E0E0;
    private static final int COL_NEAR     = 0xFFFF5252;
    private static final int COL_MID      = 0xFFFFD54F;
    private static final int COL_FAR      = 0xFF69F0AE;
    private static final int COL_HIT_BG   = 0xA0180508;
    private static final int COL_HIT_HEAD = 0xFFFF8A80;
    private static final int COL_HIT_ROW  = 0xFFFFAB91;

    // 8 направлений: ↑ перед тобой, → справа, ↓ за спиной, ← слева и т.д.
    private static final String[] ARROWS = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};

    private static final int PAD = 4;

    // ===== Кэш: чистые строки без Text — ноль обёрток =====
    private static final List<String> LINES = new ArrayList<>();
    private static final List<Integer> ROW_COLORS = new ArrayList<>();
    private static final List<String> HIT_LINES = new ArrayList<>();
    private static final List<Integer> HIT_COLORS = new ArrayList<>();
    private static int panelWidth = 0;
    private static int hitWidth = 0;

    // ===== Кэш габаритов: пересчитывается только при смене масштаба или числа строк =====
    private static float lastScale = -1f;
    private static int lastLinesSize = -1;
    private static int lastHitSize = -1;      // число строк красного блока
    private static int panelH = 0, panelW = 0, panelSW = 0, panelSH = 0;
    private static int hitH = 0, hitW = 0, hitSW = 0, hitSH = 0;

    // ===== Счётчик тиков =====
    private static int tickCounter = 0;

    // ===== Детект смены мира/игрока: телепорт, респавн, релог =====
    private static Object lastWorld;
    private static PlayerEntity lastSelf;

    // ===== Ударенные игроки =====
    private static final class Tracked {
        PlayerEntity player;
        long untilMs;
    }
    private static final Map<String, Tracked> ATTACKED = new LinkedHashMap<>();

    // ===== Кэш имён по UUID — не парсим Text заново каждые полсекунды =====
    private static final Map<UUID, String> NAME_CACHE = new HashMap<>();

    // ===== Переиспользуемые буферы =====
    private static final class Cand {
        double sqDist;
        String name;
        double dx; // смещение цели по X относительно игрока
        double dz; // смещение цели по Z относительно игрока
    }
    private static Cand[] cand = new Cand[32];
    private static int candCount = 0;
    private static final StringBuilder SB = new StringBuilder(64);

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
                // Только флаг в памяти — запись на диск только при закрытии настроек
                NearModConfig.get().panelVisible = !NearModConfig.get().panelVisible;
            }
            if (NearModConfig.get().panelVisible) {
                trackAttacked(client);
                if (++tickCounter >= REBUILD_EVERY) {
                    tickCounter = 0;
                    updateCache(client);
                }
            }
        });

        // Ударенный: фиксируем в момент самого клика — надёжнее, чем getAttacking()
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (player != client.player) return ActionResult.PASS;
            if (entity instanceof PlayerEntity pe && pe != player) {
                String n = nameOf(pe);
                Tracked t = ATTACKED.get(n);
                if (t == null) {
                    t = new Tracked();
                    ATTACKED.put(n, t);
                    while (ATTACKED.size() > MAX_HIT) {
                        String oldest = ATTACKED.keySet().iterator().next();
                        ATTACKED.remove(oldest);
                    }
                }
                // Время удержания берём из конфига — подгоняется под комбат-тег сервера
                t.untilMs = System.currentTimeMillis() + NearModConfig.get().hitHoldSeconds * 1000L;
                t.player = pe;
            }
            return ActionResult.PASS;
        });

        HudElementRegistry.addLast(Identifier.of("nearmod", "panel"), (context, tickCounter) -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player == null || client.options.hudHidden) return;
            NearModConfig cfg = NearModConfig.get();
            if (!cfg.panelVisible || LINES.isEmpty()) return;

            float s = Math.max(0.5f, Math.min(2.0f, cfg.panelScale));
            if (s != lastScale || LINES.size() != lastLinesSize) {
                lastScale = s;
                lastLinesSize = LINES.size();
                panelH = LINES.size() * 12 + PAD;
                panelW = panelWidth + 8;
                panelSW = Math.round(panelW * s);
                panelSH = Math.round(panelH * s) + 2;
                hitW = hitWidth + 8;
                hitH = HIT_LINES.size() * 12 + PAD;
                hitSW = Math.round(hitW * s);
                hitSH = Math.round(hitH * s) + 2;
                lastHitSize = HIT_LINES.size();
            } else if (HIT_LINES.size() != lastHitSize) {
                lastHitSize = HIT_LINES.size();
                hitW = hitWidth + 8;
                hitH = HIT_LINES.size() * 12 + PAD;
                hitSW = Math.round(hitW * s);
                hitSH = Math.round(hitH * s) + 2;
            }

            // Размеры окна читаем один раз за кадр
            int winW = client.getWindow().getScaledWidth();
            int winH = client.getWindow().getScaledHeight();

            // Границы экрана
            int maxX = winW - panelSW;
            int maxY = winH - panelSH;
            if (cfg.panelX > maxX) cfg.panelX = Math.max(0, maxX);
            if (cfg.panelY > maxY) cfg.panelY = Math.max(0, maxY);

            if (s == 1.0f) {
                // Быстрый путь: без матриц, рисуем прямым смещением координат
                int px = cfg.panelX, py = cfg.panelY;
                context.fill(px, py, px + panelW, py + panelH, COL_BG);
                int y = py + 3;
                for (int i = 0, n = LINES.size(); i < n; i++) {
                    context.drawText(client.textRenderer, LINES.get(i), px + 4, y, ROW_COLORS.get(i), false);
                    y += 12;
                }
            } else {
                context.getMatrices().pushMatrix();
                context.getMatrices().translate(cfg.panelX, cfg.panelY);
                context.getMatrices().scale(s, s);
                context.fill(0, 0, panelW, panelH, COL_BG);
                int y = 3;
                for (int i = 0, n = LINES.size(); i < n; i++) {
                    context.drawText(client.textRenderer, LINES.get(i), 4, y, ROW_COLORS.get(i), false);
                    y += 12;
                }
                context.getMatrices().popMatrix();
            }

            // Красный блок — своя отдельная позиция
            if (!HIT_LINES.isEmpty()) {
                int hMaxX = winW - hitSW - 2;
                int hMaxY = winH - hitSH - 2;
                if (cfg.hitX > hMaxX) cfg.hitX = Math.max(0, hMaxX);
                if (cfg.hitY > hMaxY) cfg.hitY = Math.max(0, hMaxY);

                if (s == 1.0f) {
                    int hx = cfg.hitX, hy = cfg.hitY;
                    context.fill(hx, hy, hx + hitW, hy + hitH, COL_HIT_BG);
                    int yy = hy + 3;
                    for (int i = 0, n = HIT_LINES.size(); i < n; i++) {
                        context.drawText(client.textRenderer, HIT_LINES.get(i), hx + 4, yy, HIT_COLORS.get(i), false);
                        yy += 12;
                    }
                } else {
                    context.getMatrices().pushMatrix();
                    context.getMatrices().translate(cfg.hitX, cfg.hitY);
                    context.getMatrices().scale(s, s);
                    context.fill(0, 0, hitW, hitH, COL_HIT_BG);
                    int yy = 3;
                    for (int i = 0, n = HIT_LINES.size(); i < n; i++) {
                        context.drawText(client.textRenderer, HIT_LINES.get(i), 4, yy, HIT_COLORS.get(i), false);
                        yy += 12;
                    }
                    context.getMatrices().popMatrix();
                }
            }
        });
    }

    // Ударенные: чистим просроченных, пропавших и ушедших дальше 100 м — максимум 3
    private static void trackAttacked(MinecraftClient client) {
        if (client.world == null || client.player == null) {
            if (!ATTACKED.isEmpty()) ATTACKED.clear();
            if (!NAME_CACHE.isEmpty()) NAME_CACHE.clear();
            return;
        }
        if (!ATTACKED.isEmpty()) {
            long now = System.currentTimeMillis();
            Iterator<Tracked> it = ATTACKED.values().iterator();
            while (it.hasNext()) {
                Tracked t = it.next();
                if (now > t.untilMs || t.player == null || t.player.isRemoved()) { it.remove(); continue; }
                // Ушёл дальше радиуса панели — убираем из целей, не дожидаясь таймера
                if (client.player.squaredDistanceTo(t.player) > MAX_RADIUS_SQ) it.remove();
            }
        }
    }

    // Имя игрока из кэша, с очисткой цветовых кодов §x — getString() на игрока вызывается один раз
    private static String nameOf(PlayerEntity pe) {
        return NAME_CACHE.computeIfAbsent(pe.getUuid(), u -> cleanName(pe.getName().getString()));
    }

    // Убирает цветовые коды вида §a, §c — после них остаётся чистый ник
    private static String cleanName(String s) {
        if (s.indexOf('§') < 0) return s;
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '§') { i++; continue; }
            b.append(c);
        }
        return b.toString();
    }

    // Настоящий ник Minecraft: латиница, цифры, подчёркивание, длина 3–16.
    // Всё остальное (кириллица, пробелы, «Странник», «РЫНОК») — серверный NPC.
    private static boolean isRealNick(String name) {
        int len = name.length();
        if (len < 3 || len > 16) return false;
        for (int i = 0; i < len; i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    private static void updateCache(MinecraftClient client) {
        if (!NearModConfig.get().panelVisible || client.world == null || client.player == null) {
            if (!LINES.isEmpty()) {
                LINES.clear(); ROW_COLORS.clear();
                HIT_LINES.clear(); HIT_COLORS.clear();
                panelWidth = 0; hitWidth = 0;
                lastScale = -1f;
            }
            return;
        }

        // Смена мира или игрока — полный сброс всех кэшей
        if (client.world != lastWorld || client.player != lastSelf) {
            lastWorld = client.world;
            lastSelf = client.player;
            LINES.clear(); ROW_COLORS.clear();
            HIT_LINES.clear(); HIT_COLORS.clear();
            ATTACKED.clear();
            NAME_CACHE.clear();
            candCount = 0;
            panelWidth = 0; hitWidth = 0;
            lastScale = -1f;
        }

        var players = client.world.getPlayers();
        var network = client.getNetworkHandler();

        NearModConfig cfg = NearModConfig.get();
        String search = cfg.searchNick.trim().toLowerCase();

        // Никого вокруг — одна статичная пара строк, обновляется только при первом входе
        if (players.size() <= 1) {
            if (LINES.size() != 2) {
                LINES.clear();
                ROW_COLORS.clear();
                LINES.add("Рядом");
                ROW_COLORS.add(COL_HEADER);
                LINES.add("Игроков рядом нет (всего видно: 0)");
                ROW_COLORS.add(COL_TEXT);
                panelWidth = client.textRenderer.getWidth(LINES.get(1));
                HIT_LINES.clear();
                HIT_COLORS.clear();
                hitWidth = 0;
                lastScale = -1f;
            }
            return;
        }

        candCount = 0;
        int visible = 0; // считаем только реальных игроков, а не NPC
        boolean filterByNick = !search.isEmpty();
        int maxRows = Math.max(1, Math.min(20, cfg.maxDisplay)); // настройка из конфига
        for (int i = 0, n = players.size(); i < n; i++) {
            PlayerEntity target = players.get(i);
            if (target == client.player) continue;
            double sq = client.player.squaredDistanceTo(target);
            if (sq > MAX_RADIUS_SQ) continue;
            // Слой 1: фейка нет в таб-листе — выкидываем сразу, это дешевле всего
            if (network != null && network.getPlayerListEntry(target.getUuid()) == null) continue;
            String name = nameOf(target);
            // Слой 2: ReallyWorld прописывает NPC в таб-лист, поэтому режем по формату ника
            if (!isRealNick(name)) continue;
            visible++;
            if (filterByNick && !containsIgnoreCase(name, search)) continue;
            if (candCount == cand.length) growCand();
            Cand c = cand[candCount];
            if (c == null) { c = new Cand(); cand[candCount] = c; }
            candCount++;
            c.sqDist = sq;
            c.name = name;
            c.dx = target.getX() - client.player.getX();
            c.dz = target.getZ() - client.player.getZ();
        }

        // Сортировка вставками — без sqrt и без аллокаций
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
        LINES.add("Рядом");
        ROW_COLORS.add(COL_HEADER);

        if (candCount == 0) {
            LINES.add(search.isEmpty()
                    ? "Игроков рядом нет (всего видно: " + visible + ")"
                    : "Поиск '" + search + "': никого не найдено");
            ROW_COLORS.add(COL_TEXT);
        } else {
            int shown = Math.min(candCount, maxRows);
            float yaw = client.player.getYaw();
            for (int i = 0; i < shown; i++) {
                Cand c = cand[i];
                int m = (int) Math.sqrt(c.sqDist + 0.5);
                // Угол на цель в системе Minecraft: yaw 0 = юг (+Z), 90 = запад (-X)
                double rel = Math.toDegrees(Math.atan2(-c.dx, c.dz)) - yaw;
                rel = ((rel % 360.0) + 540.0) % 360.0 - 180.0; // нормализация в [-180, 180)
                int ai = (int) Math.floor((rel + 22.5) / 45.0) & 7;
                SB.setLength(0);
                SB.append(ARROWS[ai]).append(' ').append(c.name).append(' ').append(m).append(" м");
                String line = truncate(client, SB.toString(), MAX_LINE_W);
                LINES.add(line);
                ROW_COLORS.add(colorFor(m));
            }
        }

        // Красный блок: максимум 3 строки
        HIT_LINES.clear();
        HIT_COLORS.clear();
        hitWidth = 0;
        if (!ATTACKED.isEmpty()) {
            String head = truncate(client, "⚔ Цели", MAX_HIT_W);
            HIT_LINES.add(head);
            HIT_COLORS.add(COL_HIT_HEAD);
            hitWidth = client.textRenderer.getWidth(head);
            int count = 0;
            for (Map.Entry<String, Tracked> e : ATTACKED.entrySet()) {
                if (count >= MAX_HIT) break;
                PlayerEntity pe = e.getValue().player;
                if (pe.isRemoved()) continue;
                SB.setLength(0);
                SB.append(e.getKey()).append(' ').append((int) client.player.distanceTo(pe)).append(" м");
                String line = truncate(client, SB.toString(), MAX_HIT_W);
                HIT_LINES.add(line);
                HIT_COLORS.add(COL_HIT_ROW);
                int lw = client.textRenderer.getWidth(line);
                if (lw > hitWidth) hitWidth = lw;
                count++;
            }
        }

        int pw = client.textRenderer.getWidth("Рядом");
        for (int i = 0, n = LINES.size(); i < n; i++) {
            int lw = client.textRenderer.getWidth(LINES.get(i));
            if (lw > pw) pw = lw;
        }
        panelWidth = pw;
        lastScale = -1f; // пересчитать габариты в следующем кадре
    }

    private static int colorFor(int meters) {
        return meters <= 20 ? COL_NEAR : (meters <= 50 ? COL_MID : COL_FAR);
    }

    // Обрезка строки под ширину с многоточием — вызывается только при пересборке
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
}
