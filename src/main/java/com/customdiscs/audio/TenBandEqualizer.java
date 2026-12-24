package com.customdiscs.audio;

/**
 * 10-полосный эквалайзер на peaking-биквадах, перенесённый с VKzaebal.
 *
 * <p>Формулы коэффициентов совпадают с ma_peak2 / ma_biquad из miniaudio,
 * используемого в референсе:</p>
 * <pre>
 * A = 10^(gainDb/40), a = sin(w0)/(2Q)
 * b0 = 1 + aA, b1 = -2cos(w0), b2 = 1 - aA
 * a0 = 1 + a/A, a1 = -2cos(w0), a2 = 1 - a/A
 * </pre>
 * <p>Фильтры каскадируются в 32-битном float, состояние считается по
 * транспонированной прямой форме II (как в ma_biquad).</p>
 */
public final class TenBandEqualizer {
    public static final int BAND_COUNT = EqualizerState.BAND_COUNT;

    private final int sampleRate;
    private final int channels;
    private final BandFilter[] filters = new BandFilter[BAND_COUNT];
    private final boolean[] active = new boolean[BAND_COUNT];

    public TenBandEqualizer(int sampleRate, int channels) {
        if (sampleRate < 8000 || sampleRate > 192000) {
            throw new IllegalArgumentException("Неподдерживаемая частота дискретизации: " + sampleRate);
        }
        if (channels < 1 || channels > 8) {
            throw new IllegalArgumentException("Неподдерживаемое число каналов: " + channels);
        }
        this.sampleRate = sampleRate;
        this.channels = channels;
        for (int i = 0; i < BAND_COUNT; i++) {
            filters[i] = new BandFilter(channels);
        }
    }

    public int sampleRate() {
        return sampleRate;
    }

    public int channels() {
        return channels;
    }

    /** Полоса отключена, если она вне полосы пропускания АЦП или усиление нулевое. */
    public static boolean isBandAudible(int band, int sampleRate, float gainDb) {
        float frequency = EqualizerPresets.FREQUENCIES_HZ[band];
        return Math.abs(gainDb) > 0.0001f && frequency < sampleRate * 0.49f;
    }

    /**
     * Обновляет коэффициенты. Состояние фильтров сохраняется, как при
     * ma_biquad_reinit в VKzaebal, чтобы не щёлкать при движении ползунка.
     */
    public void setGains(float[] gainsDb) {
        for (int band = 0; band < BAND_COUNT; band++) {
            float gain = gainsDb != null && band < gainsDb.length ? gainsDb[band] : 0.0f;
            gain = Float.isFinite(gain) ? EqualizerState.clamp(gain) : 0.0f;
            active[band] = isBandAudible(band, sampleRate, gain);
            if (active[band]) {
                filters[band].configure(
                    sampleRate, EqualizerPresets.FREQUENCIES_HZ[band], gain, EqualizerPresets.Q
                );
            }
        }
    }

    public void reset() {
        for (BandFilter filter : filters) {
            filter.reset();
        }
    }

    /** Обрабатывает interleaved-буфер float PCM на месте. */
    public void process(float[] interleaved) {
        process(interleaved, interleaved.length);
    }

    /** Обрабатывает первые sampleCount сэмплов interleaved-буфера float PCM на месте. */
    public void process(float[] interleaved, int sampleCount) {
        int clampedCount = Math.max(0, Math.min(interleaved.length, sampleCount));
        int frameCount = clampedCount / channels;
        if (frameCount <= 0) return;
        for (int band = 0; band < BAND_COUNT; band++) {
            if (!active[band]) continue;
            filters[band].process(interleaved, frameCount);
        }
    }

    private static final class BandFilter {
        private final int channels;
        private final double[] r1;
        private final double[] r2;
        private double b0, b1, b2, a1, a2;

        private BandFilter(int channels) {
            this.channels = channels;
            this.r1 = new double[channels];
            this.r2 = new double[channels];
        }

        private void configure(int sampleRate, double frequency, double gainDb, double q) {
            double w = 2.0 * Math.PI * frequency / sampleRate;
            double sinW = Math.sin(w);
            double cosW = Math.cos(w);
            double alpha = sinW / (2.0 * q);
            double a = Math.pow(10.0, gainDb / 40.0);
            double a0 = 1.0 + alpha / a;
            b0 = (1.0 + alpha * a) / a0;
            b1 = (-2.0 * cosW) / a0;
            b2 = (1.0 - alpha * a) / a0;
            a1 = (-2.0 * cosW) / a0;
            a2 = (1.0 - alpha / a) / a0;
        }

        private void process(float[] buffer, int frameCount) {
            for (int frame = 0; frame < frameCount; frame++) {
                int offset = frame * channels;
                for (int c = 0; c < channels; c++) {
                    double x = buffer[offset + c];
                    double y = b0 * x + r1[c];
                    r1[c] = b1 * x - a1 * y + r2[c];
                    r2[c] = b2 * x - a2 * y;
                    buffer[offset + c] = (float) y;
                }
            }
        }

        private void reset() {
            java.util.Arrays.fill(r1, 0.0);
            java.util.Arrays.fill(r2, 0.0);
        }
    }
}
