package com.customdiscs.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Общие настройки мода (config/customdiscs/config.json). */
public final class ModConfig {
    public static final int DEFAULT_ALBUM_MAX_DISCS = 8;
    public static final int MIN_ALBUM_MAX_DISCS = 1;
    public static final int MAX_ALBUM_MAX_DISCS = 64;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static volatile int albumMaxDiscs = DEFAULT_ALBUM_MAX_DISCS;
    private static volatile boolean loaded = false;

    private ModConfig() {}

    private static Path path() {
        return FabricLoader.getInstance().getConfigDir()
            .resolve("customdiscs").resolve("config.json");
    }

    public static void load() {
        loaded = true;
        Path file = path();
        if (!Files.isRegularFile(file)) {
            albumMaxDiscs = DEFAULT_ALBUM_MAX_DISCS;
            return;
        }
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                .getAsJsonObject();
            if (root.has("albumMaxDiscs") && root.get("albumMaxDiscs").isJsonPrimitive()) {
                albumMaxDiscs = clamp(root.get("albumMaxDiscs").getAsInt());
            }
        } catch (Exception ignored) {
            albumMaxDiscs = DEFAULT_ALBUM_MAX_DISCS;
        }
    }

    public static void save() throws IOException {
        Path file = path();
        Files.createDirectories(file.getParent());
        JsonObject root = new JsonObject();
        root.addProperty("albumMaxDiscs", albumMaxDiscs);
        Files.writeString(file, GSON.toJson(root), StandardCharsets.UTF_8);
    }

    public static int albumMaxDiscs() {
        if (!loaded) load();
        return albumMaxDiscs;
    }

    public static void setAlbumMaxDiscs(int value) throws IOException {
        loaded = true;
        albumMaxDiscs = clamp(value);
        save();
    }

    private static int clamp(int v) {
        return Math.max(MIN_ALBUM_MAX_DISCS, Math.min(MAX_ALBUM_MAX_DISCS, v));
    }
}
