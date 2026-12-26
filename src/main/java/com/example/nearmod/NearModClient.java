package com.example.nearmod;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;

public class NearModClient implements ClientModInitializer {
    private static final double MAX_RADIUS = 100.0;

    @Override
    public void onInitializeClient() {
        HudRenderCallback.EVENT.register((drawContext, tickCounter) -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.player == null || client.world == null || client.options.hudHidden) {
                return;
            }

            int y = 10;
            for (PlayerEntity target : client.world.getPlayers()) {
                if (target == client.player) continue;

                double distance = client.player.distanceTo(target);
                if (distance > MAX_RADIUS) continue;

                double dx = target.getX() - client.player.getX();
                double dz = target.getZ() - client.player.getZ();

                // Направление относительно того, куда ты смотришь
                double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
                double rel = targetYaw - client.player.getYaw();
                rel = ((rel % 360) + 540) % 360 - 180;

                String arrow = arrowFor(rel);

                String line = arrow + " " + target.getName().getString()
                        + String.format(" %.0f м", distance);
                drawContext.drawText(client.textRenderer, line, 10, y, 0xFFFFFF, true);
                y += 12;
            }
        });
    }

    private static String arrowFor(double rel) {
        String[] arrows = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};
        int idx = (int) Math.round(rel / 45.0);
        idx = ((idx % 8) + 8) % 8;
        return arrows[idx];
    }
}
