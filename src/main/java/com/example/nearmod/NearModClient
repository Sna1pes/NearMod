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
                if (distance <= MAX_RADIUS) {
                    String line = String.format("%s [%.0fм]", target.getName().getString(), distance);
                    drawContext.drawText(client.textRenderer, line, 10, y, 0xFFFFFF, true);
                    y += 10;
                }
            }
        });
    }
}
