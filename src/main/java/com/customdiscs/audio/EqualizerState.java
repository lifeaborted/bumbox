package com.customdiscs.audio;

import java.util.Arrays;

/**
 * Неизменяемый снимок настроек эквалайзера.
 *
 * <p>Схема повторяет VKzaebal: 10 полос, усиление каждой полосы ограничено
 * диапазоном -12..+12 дБ. Revision позволяет аудиопотоку понять, что таблицу
 * коэффициентов пора пересчитать, не блокируя поток звука.</p>
 */
public final class EqualizerState {
    public static final int BAND_COUNT = 10;
    public static final float MIN_GAIN_DB = -12.0f;
    public static final float MAX_GAIN_DB = 12.0f;
    public static final String CUSTOM_PRESET = "Custom";

    private static final EqualizerState DEFAULT = new EqualizerState(
        false, new float[BAND_COUNT], EqualizerPresets.Preset.FLAT.presetName(), 0L
    );

    private final boolean enabled;
    private final float[] gainsDb;
    private final String preset;
    private final long revision;

    public EqualizerState(boolean enabled, float[] gainsDb, String preset, long revision) {
        float[] copy = new float[BAND_COUNT];
        for (int i = 0; i < BAND_COUNT; i++) {
            float value = gainsDb != null && i < gainsDb.length ? gainsDb[i] : 0.0f;
            copy[i] = Float.isFinite(value) ? clamp(value) : 0.0f;
        }
        this.enabled = enabled;
        this.gainsDb = copy;
        this.preset = preset == null || preset.isBlank() ? EqualizerPresets.Preset.FLAT.presetName() : preset;
        this.revision = revision;
    }

    public static EqualizerState defaults() {
        return DEFAULT;
    }

    public boolean enabled() {
        return enabled;
    }

    public float[] gainsDb() {
        return gainsDb.clone();
    }

    public float gainDb(int band) {
        return gainsDb[checkBand(band)];
    }

    public String preset() {
        return preset;
    }

    public long revision() {
        return revision;
    }

    public EqualizerState withEnabled(boolean value, long nextRevision) {
        if (value == enabled) return this;
        return new EqualizerState(value, gainsDb, preset, nextRevision);
    }

    /** Ручная правка полосы, как в VKzaebal: включает EQ и помечает пресет Custom. */
    public EqualizerState withBandGain(int band, float gainDb, long nextRevision) {
        int index = checkBand(band);
        float clamped = Float.isFinite(gainDb) ? clamp(gainDb) : 0.0f;
        float[] next = gainsDb.clone();
        next[index] = clamped;
        if (Arrays.equals(next, gainsDb) && preset.equals(CUSTOM_PRESET) && enabled) return this;
        return new EqualizerState(true, next, CUSTOM_PRESET, nextRevision);
    }

    /** Применение пресета, как в VKzaebal: пресет сразу включает обработку. */
    public EqualizerState withPreset(EqualizerPresets.Preset value, long nextRevision) {
        return new EqualizerState(true, value.gains(), value.presetName(), nextRevision);
    }

    public static float clamp(float valueDb) {
        return Math.max(MIN_GAIN_DB, Math.min(MAX_GAIN_DB, valueDb));
    }

    private static int checkBand(int band) {
        if (band < 0 || band >= BAND_COUNT) {
            throw new IllegalArgumentException("Полоса эквалайзера вне диапазона: " + band);
        }
        return band;
    }
}
