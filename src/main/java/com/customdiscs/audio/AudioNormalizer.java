// src/main/java/com/customdiscs/audio/AudioNormalizer.java
package com.customdiscs.audio;

public final class AudioNormalizer {
    private static final double TARGET_RMS = 0.24;
    private static final double MAX_GAIN = 3.5;
    private static final double MIN_GAIN = 0.2;
    private static final double KNEE = 0.88;

    // Лёгкий Low-Shelf EQ для компенсации моно 3D OpenAL (+2.0 дБ ниже 140 Гц)
    private static final double BASS_FREQ_HZ = 140.0;
    private static final double BASS_GAIN_DB = 2.0;

    public static void normalizeAndLimit(short[] monoPcm) {
        normalizeAndLimit(monoPcm, ImaAdpcmCodec.SAMPLE_RATE);
    }

    public static void normalizeAndLimit(short[] monoPcm, int sampleRate) {
        if (monoPcm.length == 0) return;

        // 1. Low-shelf biquad фильтр (Audio EQ Cookbook) — 0 аллокаций в куче (два прохода in-place)
        double a = Math.pow(10.0, BASS_GAIN_DB / 40.0);
        double w0 = 2.0 * Math.PI * BASS_FREQ_HZ / Math.max(8000, sampleRate);
        double cosW = Math.cos(w0);
        double sinW = Math.sin(w0);
        double alpha = sinW * 0.5 * Math.sqrt((a + 1.0 / a) * (1.0 / 0.707 - 1.0) + 2.0);
        double twoSqrtAAlpha = 2.0 * Math.sqrt(a) * alpha;

        double b0 = a * ((a + 1.0) - (a - 1.0) * cosW + twoSqrtAAlpha);
        double b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW);
        double b2 = a * ((a + 1.0) - (a - 1.0) * cosW - twoSqrtAAlpha);
        double a0 = (a + 1.0) + (a - 1.0) * cosW + twoSqrtAAlpha;
        double a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW);
        double a2 = (a + 1.0) + (a - 1.0) * cosW - twoSqrtAAlpha;
        b0 /= a0; b1 /= a0; b2 /= a0; a1 /= a0; a2 /= a0;

        // Проход 1: расчёт RMS после фильтра без выделения double[] (~85 МБ экономии на 4-минутный трек!)
        double x1 = 0.0, x2 = 0.0, y1 = 0.0, y2 = 0.0;
        double sumSq = 0.0;
        for (int i = 0; i < monoPcm.length; i++) {
            double x0 = monoPcm[i] / 32768.0;
            double y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x0;
            y2 = y1; y1 = y0;
            sumSq += y0 * y0;
        }

        // 2. Проход 2: повтор фильтрации + нормализация + мягкий лимитер прямо в monoPcm
        double rms = Math.sqrt(sumSq / monoPcm.length);
        double gain = (rms > 1e-5) ? Math.clamp(TARGET_RMS / rms, MIN_GAIN, MAX_GAIN) : 1.0;

        x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0;
        for (int i = 0; i < monoPcm.length; i++) {
            double x0 = monoPcm[i] / 32768.0;
            double y0 = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x0;
            y2 = y1; y1 = y0;

            double sample = y0 * gain;
            double abs = Math.abs(sample);
            double limited;
            if (abs <= KNEE) {
                limited = sample;
            } else {
                double excess = (abs - KNEE) / (1.0 - KNEE);
                limited = Math.copySign(KNEE + (1.0 - KNEE) * Math.tanh(excess), sample);
            }
            monoPcm[i] = (short) Math.clamp(Math.round(limited * 32767.0), -32768, 32767);
        }
    }
}
