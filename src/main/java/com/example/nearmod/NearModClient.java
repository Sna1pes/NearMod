package com.example.nearmod;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.player.PlayerEntity;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class NearModClient implements ClientModInitializer {
    private static final double MAX_RADIUS = 100.0;
    private static KeyBinding openConfig;

    @Override
    public void onInitializeClient() {
        NearModConfig.load();

        openConfig = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.nearmod.settings", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_G, KeyBinding.Category.MISC));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openConfig.wasPressed()) {
                client.setScreen(new NearModConfigScreen());
            }
        });

        HudRenderCallback.EVENT.register((drawContext, tickCounter) -> {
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

            int shown = 0;
            int y = 10;
            for (PlayerEntity target : near) {
                if (shown >= NearModConfig.get().maxDisplay) break;

                double distance = client.player.distanceTo(target);
                String arrow = arrowFor(relAngle(client, target));

                drawContext.drawText(client.textRenderer,
                        arrow + " " + target.getName().getString()
                                + String.format(" %.0f м", distance),
                        10, y, 0xFFFFFF, true);
                y += 12;
                shown++;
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
