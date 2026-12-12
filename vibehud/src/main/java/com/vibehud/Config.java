package com.vibehud;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

public class Config {
    public boolean card = true;
    public boolean pill = true;
    public boolean lyrics = true;
    public boolean orbit = true; // lyrics hang in the world around you (first + third person)
    public boolean fx = true;    // particles, glow, pulse
    public int lyricsOffsetMs = 0;
    // HUD positions: pixel offsets (GUI scale) from the default spot
    public int cardX = 0, cardY = 0, pillX = 0, pillY = 0, lyricsX = 0, lyricsY = 0;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("vibehud.json");
    }

    public static Config load() {
        try {
            if (Files.exists(file())) {
                Config c = GSON.fromJson(Files.readString(file()), Config.class);
                if (c != null) return c;
            }
        } catch (Exception ignored) {
        }
        Config c = new Config();
        c.save();
        return c;
    }

    public synchronized void save() {
        try {
            Files.writeString(file(), GSON.toJson(this));
        } catch (Exception ignored) {
        }
    }
}
