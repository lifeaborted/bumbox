package com.customdiscs.audio;

import java.util.List;
import java.util.Locale;

/**
 * Пресеты и частотная сетка перенесены из VKzaebal
 * (src/core/audio/miniaudio/MiniaudioEngine.{h,cpp}, EqualizerModalComponent.cpp).
 */
public final class EqualizerPresets {
    public static final float Q = 1.414f;
    public static final float[] FREQUENCIES_HZ = {
        31.0f, 62.0f, 125.0f, 250.0f, 500.0f,
        1000.0f, 2000.0f, 4000.0f, 8000.0f, 16000.0f
    };
    public static final String[] FREQUENCY_LABELS = {
        "31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k"
    };

    public enum Preset {
        FLAT("Flat", 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
        BASS_BOOST("Bass Boost", 6, 5, 3, 1, 0, 0, 0, 0, 0, 0),
        BASS_REDUCER("Bass Reducer", -6, -5, -3, -1, 0, 0, 0, 0, 0, 0),
        TREBLE_BOOST("Treble Boost", 0, 0, 0, 0, 0, 1, 3, 5, 6, 7),
        VOCAL_BOOST("Vocal Boost", -2, -1, 0, 2, 4, 4, 2, 1, 0, -1),
        ROCK("Rock", 5, 3, 1, -1, -2, 0, 2, 4, 5, 6),
        POP("Pop", -1, 1, 3, 4, 3, 0, -1, -1, 1, 2),
        ELECTRONIC("Electronic", 5, 4, 2, 0, -2, 1, 0, 2, 4, 5),
        CLASSICAL("Classical", 4, 3, 2, 1, -1, -1, 0, 2, 3, 4);

        private final String presetName;
        private final float[] gainsDb;

        Preset(String presetName, float... gainsDb) {
            this.presetName = presetName;
            this.gainsDb = gainsDb.clone();
        }

        public String presetName() {
            return presetName;
        }

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        public String translationKey() {
            return "gui.customdiscs.boombox.preset." + id();
        }

        public float[] gains() {
            return gainsDb.clone();
        }
    }

    public static final List<Preset> SELECTABLE = List.of(
        Preset.FLAT, Preset.BASS_BOOST, Preset.BASS_REDUCER, Preset.TREBLE_BOOST,
        Preset.VOCAL_BOOST, Preset.ROCK, Preset.POP, Preset.ELECTRONIC, Preset.CLASSICAL
    );

    private EqualizerPresets() {}

    public static Preset byPresetName(String name) {
        for (Preset preset : SELECTABLE) {
            if (preset.presetName().equalsIgnoreCase(name)
                || preset.id().equalsIgnoreCase(name)) {
                return preset;
            }
        }
        return Preset.FLAT;
    }

    /** Следующий именованный пресет; Custom начинает с Flat. */
    public static Preset next(String currentName) {
        for (int i = 0; i < SELECTABLE.size(); i++) {
            if (SELECTABLE.get(i).presetName().equalsIgnoreCase(currentName)) {
                return SELECTABLE.get((i + 1) % SELECTABLE.size());
            }
        }
        return SELECTABLE.get(0);
    }
}
