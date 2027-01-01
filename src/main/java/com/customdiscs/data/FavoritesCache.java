package com.customdiscs.data;

import com.customdiscs.services.TrackProviders;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Локальный JSON-кэш избранных треков по сервисам (vk / yandex / youtube / soundcloud).
 * Позволяет мгновенно открывать большие списки избранного без повторного API-запроса.
 */
public final class FavoritesCache {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private static final Gson GSON = new GsonBuilder().create();
    public static final long DEFAULT_TTL_MS = 10 * 60_000L;

    private static boolean loaded;
    private static Map<String, Entry> memory = new HashMap<>();

    private FavoritesCache() {}

    public record Entry(List<TrackProviders.FavoriteTrack> tracks, long updatedAtMs) {
        public Entry {
            tracks = tracks == null ? List.of() : List.copyOf(tracks);
        }

        public boolean isEmpty() {
            return tracks.isEmpty();
        }

        public boolean isStale(long ttlMs) {
            return updatedAtMs <= 0L || (System.currentTimeMillis() - updatedAtMs) > ttlMs;
        }
    }

    private static Path defaultFile() {
        return FabricLoader.getInstance().getConfigDir()
            .resolve("customdiscs").resolve("favorites_cache.json");
    }

    private static String normalizeService(String service) {
        return service == null ? "" : service.trim().toLowerCase(Locale.ROOT);
    }

    private static void ensureLoaded() {
        if (loaded) return;
        loaded = true;
        memory = new HashMap<>(loadAll(defaultFile()));
    }

    public static synchronized Entry get(String service) {
        ensureLoaded();
        Entry entry = memory.get(normalizeService(service));
        return entry != null ? entry : new Entry(List.of(), 0L);
    }

    public static synchronized void put(String service, List<TrackProviders.FavoriteTrack> tracks) {
        String key = normalizeService(service);
        if (key.isEmpty()) return;
        ensureLoaded();
        memory.put(key, new Entry(tracks, System.currentTimeMillis()));
        try {
            saveAll(defaultFile(), memory);
        } catch (IOException e) {
            LOGGER.warn("Failed to persist favorites cache: {}", e.getMessage());
        }
    }

    public static synchronized void clear(String service) {
        String key = normalizeService(service);
        if (key.isEmpty()) return;
        ensureLoaded();
        if (memory.remove(key) != null) {
            try {
                saveAll(defaultFile(), memory);
            } catch (IOException e) {
                LOGGER.warn("Failed to clear favorites cache for {}: {}", key, e.getMessage());
            }
        }
    }

    public static Map<String, Entry> loadAll(Path file) {
        Map<String, Entry> result = new HashMap<>();
        if (file == null || !Files.isRegularFile(file)) return result;
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            JsonElement parsed = JsonParser.parseString(raw);
            if (!parsed.isJsonObject()) return result;
            JsonObject root = parsed.getAsJsonObject();
            for (var prop : root.entrySet()) {
                if (!prop.getValue().isJsonObject()) continue;
                JsonObject obj = prop.getValue().getAsJsonObject();
                long updatedAtMs = obj.has("updatedAtMs") && obj.get("updatedAtMs").isJsonPrimitive()
                    ? obj.get("updatedAtMs").getAsLong() : 0L;
                List<TrackProviders.FavoriteTrack> tracks = new ArrayList<>();
                if (obj.has("tracks") && obj.get("tracks").isJsonArray()) {
                    for (JsonElement el : obj.getAsJsonArray("tracks")) {
                        if (!el.isJsonObject()) continue;
                        JsonObject t = el.getAsJsonObject();
                        String url = str(t, "url");
                        if (url.isEmpty()) continue;
                        tracks.add(new TrackProviders.FavoriteTrack(
                            str(t, "source"),
                            url,
                            str(t, "artist"),
                            str(t, "title"),
                            t.has("durationSec") && t.get("durationSec").isJsonPrimitive() ? t.get("durationSec").getAsInt() : 0,
                            t.has("labelColor") && t.get("labelColor").isJsonPrimitive() ? t.get("labelColor").getAsInt() : 0xFFFFFF,
                            str(t, "artwork")
                        ));
                    }
                }
                result.put(normalizeService(prop.getKey()), new Entry(tracks, updatedAtMs));
            }
        } catch (Exception e) {
            LOGGER.warn("Corrupt favorites cache {}, ignoring: {}", file, e.getMessage());
            return new HashMap<>();
        }
        return result;
    }

    public static void saveAll(Path file, Map<String, Entry> map) throws IOException {
        if (file == null) return;
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);

        JsonObject root = new JsonObject();
        for (var entry : map.entrySet()) {
            Entry val = entry.getValue();
            if (val == null) continue;
            JsonObject obj = new JsonObject();
            obj.addProperty("updatedAtMs", val.updatedAtMs());
            JsonArray arr = new JsonArray();
            for (TrackProviders.FavoriteTrack t : val.tracks()) {
                JsonObject item = new JsonObject();
                item.addProperty("source", t.source() == null ? "" : t.source());
                item.addProperty("url", t.url() == null ? "" : t.url());
                item.addProperty("artist", t.artist() == null ? "" : t.artist());
                item.addProperty("title", t.title() == null ? "" : t.title());
                item.addProperty("durationSec", t.durationSec());
                item.addProperty("labelColor", t.labelColor());
                item.addProperty("artwork", t.artwork() == null ? "" : t.artwork());
                arr.add(item);
            }
            obj.add("tracks", arr);
            root.add(normalizeService(entry.getKey()), obj);
        }
        Files.writeString(file, GSON.toJson(root), StandardCharsets.UTF_8);
    }

    private static String str(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : "";
    }
}
