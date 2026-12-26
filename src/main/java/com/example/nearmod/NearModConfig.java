package com.example.nearmod;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

public class NearModConfig {
private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("nearmod.json");

private static final NearModConfig INSTANCE = new NearModConfig();

public String searchNick = "";
public int maxDisplay = 10;
public boolean panelVisible = true;   // видимость панели
public int panelX = 5;                // позиция панели
public int panelY = 5;
public float panelScale = 1.0f;       // размер: 0.5 — 2.0

public static NearModConfig get() { return INSTANCE; }

public static void load() {
    try {
        if (Files.exists(FILE)) {
            NearModConfig c = GSON.fromJson(Files.readString(FILE), NearModConfig.class);
            if (c != null) {
                INSTANCE.searchNick = c.searchNick == null ? "" : c.searchNick;
                INSTANCE.maxDisplay = Math.max(1, c.maxDisplay);
                INSTANCE.panelVisible = c.panelVisible;
                INSTANCE.panelX = c.panelX;
                INSTANCE.panelY = c.panelY;
                INSTANCE.panelScale = (c.panelScale < 0.5f || c.panelScale > 2.0f) ? 1.0f : c.panelScale;
            }
        }
    } catch (Exception ignored) {}
}

public static void save() {
    try {
        Files.createDirectories(FILE.getParent());
        Files.writeString(FILE, GSON.toJson(INSTANCE));
    } catch (Exception ignored) {}
}
}
