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
import java.util.Comparator;
import java.util.List;

public class NearModClient implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("NearMod");
    private static final double MAX_RADIUS = 100.0;
    private static KeyBinding openConfig;

    @Override
    public void onInitializeClient() {
        LOGGER.info("NearMod v3 initialized");

        NearModConfig.load();

        openConfig = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.nearmod.settings", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, KeyBinding.Category.MISC));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openConfig.wasPressed()) {
                client.setScreen(new NearModConfigScreen());
            }
        });

        // Новый HUD API (1.21.6+) вместо устаревшего HudRenderCallback
        HudElementRegistry.addLast(Identifier.of("nearmod", "panel"), (context, tickCounter) -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player == null || client.world == null || client.options.hudHidden) return;

            String search = NearModConfig.get().searchNick.trim().toLowerCase();

            List<PlayerEntity> near = new ArrayList<>();
            for (PlayerEntity target : client.world.getPlayers()) {
                if (target == client.player) continue;
                if (client.player.distanceTo(target) > MAX_RADIUS) continue;
                if (!search.isEmpty()
                        && !target.getName().getString().toLowerCase().contains(search)) continue;
                near.add(target);
            }
            near.sort(Comparator.comparingDouble(client.player::distanceTo));

            List<String> lines = new ArrayList<>();
            if (near.isEmpty()) {
                int visible = client.world.getPlayers().size() - 1;
                lines.add("NearMod v3");
                lines.add(search.isEmpty()
                        ? "Игроков рядом нет (всего видно: " + visible + ")"
                        : "Поиск '" + search + "': никого не найдено");
            } else {
                int shown = 0;
                for (PlayerEntity target : near) {
                    if (shown >= NearModConfig.get().maxDisplay) break;
                    double distance = client.player.distanceTo(target);
                    String arrow = arrowFor(relAngle(client, target));
                    lines.add(arrow + " " + target.getName().getString()
                            + String.format(" %.0f м", distance));
                    shown++;
                }
            }

            // Чёрная полупрозрачная панель под весь блок текста
            int panelWidth = 0;
            for (String line : lines) {
                panelWidth = Math.max(panelWidth, client.textRenderer.getWidth(line));
            }
            int x0 = 5, y0 = 5, pad = 4;
            context.fill(x0, y0, x0 + panelWidth + pad * 2, y0 + lines.size() * 12 + pad, 0x90000000);

            int y = y0 + pad;
            for (String line : lines) {
                context.drawText(client.textRenderer, line, x0 + pad, y, 0xFFFFFF, true);
                y += 12;
            }
        });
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
