package com.nicely.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

/** Einstellungen, gespeichert in .minecraft/config/dtabshower.json */
public class Config {
    public static boolean popDisplay = true;     // Single/Double/Triple-Anzeige
    public static boolean popInChat = false;     // Anzeige zusätzlich im Chat
    public static boolean autoHit = false;       // Crystal automatisch schlagen
    public static boolean tripleEnabled = false; // Auto-Triple-Tap-Taste aktiv
    public static int hitDelay = 0;              // Ticks zwischen Setzen und Schlagen (0-4)
    public static int crystalGap = 6;            // Mindestabstand zwischen zwei Crystal-Explosionen in Ticks (0-14)

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("dtabshower.json");
    }

    private static class Data {
        boolean popDisplay = true, popInChat = false, autoHit = false, tripleEnabled = false;
        int hitDelay = 0;
        int crystalGap = 6;
    }

    public static void load() {
        try {
            if (Files.exists(file())) {
                Data d = GSON.fromJson(Files.readString(file()), Data.class);
                if (d != null) {
                    popDisplay = d.popDisplay; popInChat = d.popInChat; autoHit = d.autoHit;
                    tripleEnabled = d.tripleEnabled; hitDelay = Math.max(0, Math.min(4, d.hitDelay));
                    crystalGap = Math.max(0, Math.min(14, d.crystalGap));
                }
            }
        } catch (Exception ignored) { }
    }

    public static void save() {
        try {
            Data d = new Data();
            d.popDisplay = popDisplay; d.popInChat = popInChat; d.autoHit = autoHit;
            d.tripleEnabled = tripleEnabled; d.hitDelay = hitDelay; d.crystalGap = crystalGap;
            Files.writeString(file(), GSON.toJson(d));
        } catch (Exception ignored) { }
    }
}
