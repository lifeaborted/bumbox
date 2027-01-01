package com.customdiscs.audio;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Сохранение настроек бумбокса в config/customdiscs/boombox.json. */
public final class BoomboxSettings {
    public static final float DEFAULT_VOLUME = 0.8f;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private BoomboxSettings() {}

    public record Snapshot(EqualizerState equalizer, float volume, boolean repeat, boolean shuffle) {
        public Snapshot(EqualizerState equalizer, float volume) {
            this(equalizer, volume, false, false);
        }

        public Snapshot(EqualizerState equalizer, float volume, boolean repeat) {
            this(equalizer, volume, repeat, false);
        }

        public static Snapshot defaults() {
            return new Snapshot(EqualizerState.defaults(), DEFAULT_VOLUME, false, false);
        }
    }

    public static Snapshot load(Path file) {
        if (!Files.isRegularFile(file)) return Snapshot.defaults();
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8))
                .getAsJsonObject();
            boolean enabled = root.has("enabled") && root.get("enabled").getAsBoolean();
            String preset = root.has("preset") && root.get("preset").isJsonPrimitive()
                ? root.get("preset").getAsString() : EqualizerPresets.Preset.FLAT.presetName();
            float[] gains = new float[EqualizerState.BAND_COUNT];
            if (root.has("gains") && root.get("gains").isJsonArray()) {
                JsonArray values = root.getAsJsonArray("gains");
                for (int i = 0; i < gains.length && i < values.size(); i++) {
                    JsonElement value = values.get(i);
                    gains[i] = value.isJsonPrimitive() ? value.getAsFloat() : 0.0f;
                }
            }
            EqualizerState state = new EqualizerState(enabled, gains, preset, 0L);
            float volume = root.has("volume") && root.get("volume").isJsonPrimitive()
                ? root.get("volume").getAsFloat() : DEFAULT_VOLUME;
            if (!Float.isFinite(volume)) volume = DEFAULT_VOLUME;
            volume = Math.max(0.0f, Math.min(1.0f, volume));
            boolean repeat = root.has("repeat") && root.get("repeat").isJsonPrimitive()
                && root.get("repeat").getAsBoolean();
            boolean shuffle = root.has("shuffle") && root.get("shuffle").isJsonPrimitive()
                && root.get("shuffle").getAsBoolean();
            return new Snapshot(state, volume, repeat, shuffle);
        } catch (Exception ignored) {
            return Snapshot.defaults();
        }
    }

    public static void save(Path file, EqualizerState state, float volume) throws IOException {
        save(file, state, volume, false, false);
    }

    public static void save(Path file, EqualizerState state, float volume, boolean repeat) throws IOException {
        save(file, state, volume, repeat, false);
    }

    public static void save(Path file, EqualizerState state, float volume, boolean repeat, boolean shuffle) throws IOException {
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);

        JsonObject root = new JsonObject();
        root.addProperty("enabled", state.enabled());
        root.addProperty("preset", state.preset());
        root.addProperty("volume", Math.max(0.0f, Math.min(1.0f, volume)));
        root.addProperty("repeat", repeat);
        root.addProperty("shuffle", shuffle);
        JsonArray gains = new JsonArray();
        for (float gain : state.gainsDb()) {
            gains.add(gain);
        }
        root.add("gains", gains);
        Files.writeString(file, GSON.toJson(root), StandardCharsets.UTF_8);
    }
}
