package com.customdiscs.audio;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TenBandEqualizerTest {
    private static final int SAMPLE_RATE = 44_100;

    @Test
    void flatEqualizerIsBitTransparent() {
        float[] input = makeSignal(SAMPLE_RATE, 1.0, 440.0);
        float[] output = input.clone();
        TenBandEqualizer equalizer = new TenBandEqualizer(SAMPLE_RATE, 1);
        equalizer.setGains(new float[EqualizerState.BAND_COUNT]);

        equalizer.process(output);

        assertArrayEquals(input, output, 0.0f);
    }

    @Test
    void peakingFilterBoostsAndCutsAtItsCenterFrequency() {
        assertGainDb(1_000.0, 12.0, 11.5, 12.5);
        assertGainDb(1_000.0, -3.5, -4.6, -3.4);
        assertGainDb(1_000.0, -12.0, -12.4, -11.6);
        assertGainDb(500.0, 6.0, 5.5, 6.5);
        assertGainDb(500.0, -12.0, -12.4, -11.6);
    }

    @Test
    void bassPeakingFilterWorksAtLowFrequency() {
        assertGainDb(31.0, 6.0, 5.0, 7.0);
    }

    @Test
    void bandDoesNotChangeDistantFrequency() {
        // Полоса +12 дБ на 1 кГц почти не должна влиять на 31 Гц.
        double gainDb = measureGainDb(31.0, bandsWithGain(1_000.0, 12.0), 5.0, 2.0);
        assertTrue(Math.abs(gainDb) < 0.5, "31 Гц не должно усиливаться полосой 1 кГц: " + gainDb);
    }

    @Test
    void stereoChannelsAreIndependent() {
        float[] input = new float[20_000 * 2];
        for (int i = 0; i < 20_000; i++) {
            input[i * 2] = (float) Math.sin(2.0 * Math.PI * 1_000.0 * i / SAMPLE_RATE) * 0.1f;
            input[i * 2 + 1] = 0.0f;
        }
        float[] output = input.clone();
        TenBandEqualizer equalizer = new TenBandEqualizer(SAMPLE_RATE, 2);
        equalizer.setGains(bandsWithGain(1_000.0, 12.0));

        equalizer.process(output);

        for (int i = 0; i < 20_000; i++) {
            assertEquals(0.0f, output[i * 2 + 1], 0.0f, "Правый канал должен остаться тишиной");
        }
        double leftRms = rms(output, 2, 10_000, 10_000);
        assertTrue(leftRms > 0.1, "Левый канал должен быть обработан");
    }

    @Test
    void bandAboveNyquistIsBypassed() {
        assertFalse(TenBandEqualizer.isBandAudible(9, 32_000, 12.0f));
        assertTrue(TenBandEqualizer.isBandAudible(9, 44_100, 12.0f));
        float[] input = makeSignal(32_000, 0.5, 440.0);
        float[] output = input.clone();
        TenBandEqualizer equalizer = new TenBandEqualizer(32_000, 1);
        float[] gains = new float[EqualizerState.BAND_COUNT];
        gains[9] = 12.0f;
        equalizer.setGains(gains);

        equalizer.process(output);

        assertArrayEquals(input, output, 0.0f);
    }

    @Test
    void allReferencePresetsHaveTenBandsInRange() {
        List<EqualizerPresets.Preset> presets = EqualizerPresets.SELECTABLE;
        assertEquals(9, presets.size());
        for (EqualizerPresets.Preset preset : presets) {
            float[] gains = preset.gains();
            assertEquals(EqualizerState.BAND_COUNT, gains.length, preset.name());
            for (float gain : gains) {
                assertTrue(gain >= EqualizerState.MIN_GAIN_DB && gain <= EqualizerState.MAX_GAIN_DB);
            }
        }
        assertArrayEquals(new float[]{6, 5, 3, 1, 0, 0, 0, 0, 0, 0},
            EqualizerPresets.Preset.BASS_BOOST.gains());
        assertArrayEquals(new float[]{0, 0, 0, 0, 0, 1, 3, 5, 6, 7},
            EqualizerPresets.Preset.TREBLE_BOOST.gains());
        assertArrayEquals(new float[]{5, 3, 1, -1, -2, 0, 2, 4, 5, 6},
            EqualizerPresets.Preset.ROCK.gains());
        assertArrayEquals(new float[]{-2, -1, 0, 2, 4, 4, 2, 1, 0, -1},
            EqualizerPresets.Preset.VOCAL_BOOST.gains());
    }

    @Test
    void stateClampsAndMarksManualEditsAsCustom() {
        EqualizerState state = EqualizerState.defaults();
        EqualizerState edited = state.withBandGain(5, 99.0f, 7L);

        assertEquals(7L, edited.revision());
        assertTrue(edited.enabled());
        assertEquals("Custom", edited.preset());
        assertEquals(12.0f, edited.gainDb(5));
        assertEquals(-12.0f, edited.withBandGain(0, -100.0f, 8L).gainDb(0));
        assertFalse(state.enabled(), "Исходный снимок не должен меняться");

        float[] copy = edited.gainsDb();
        copy[0] = 123.0f;
        assertEquals(0.0f, edited.gainDb(0), "gainsDb() должен возвращать копию");
    }

    @Test
    void cyclePresetWrapsAndCustomStartsAtFlat() {
        assertEquals(EqualizerPresets.Preset.BASS_BOOST,
            EqualizerPresets.next(EqualizerPresets.Preset.FLAT.presetName()));
        assertEquals(EqualizerPresets.Preset.FLAT,
            EqualizerPresets.next(EqualizerPresets.Preset.CLASSICAL.presetName()));
        assertEquals(EqualizerPresets.Preset.FLAT, EqualizerPresets.next("Custom"));
        assertEquals(EqualizerPresets.Preset.ROCK, EqualizerPresets.byPresetName("Rock"));
        assertEquals(EqualizerPresets.Preset.FLAT, EqualizerPresets.byPresetName("unknown"));
    }

    private static float[] makeSignal(int sampleRate, double seconds, double hz) {
        int count = (int) Math.round(sampleRate * seconds);
        float[] samples = new float[count];
        for (int i = 0; i < count; i++) {
            samples[i] = (float) (0.1 * Math.sin(2.0 * Math.PI * hz * i / sampleRate));
        }
        return samples;
    }

    private static float[] bandsWithGain(double hz, double gainDb) {
        float[] gains = new float[EqualizerState.BAND_COUNT];
        for (int i = 0; i < EqualizerPresets.FREQUENCIES_HZ.length; i++) {
            if (Math.abs(EqualizerPresets.FREQUENCIES_HZ[i] - hz) < 0.01) gains[i] = (float) gainDb;
        }
        return gains;
    }

    private static void assertGainDb(double frequency, double gainInDb,
                                     double expectedMin, double expectedMax) {
        double measured = measureGainDb(frequency, bandsWithGain(frequency, gainInDb), 4.0, 1.0);
        assertTrue(measured >= expectedMin && measured <= expectedMax,
            String.format("Ожидалось усиление %.1f..%.1f дБ на %.0f Гц, получено %.3f дБ",
                expectedMin, expectedMax, frequency, measured));
    }

    /** Измеряет установившееся усиление синусоиды в дБ. */
    private static double measureGainDb(double frequency, float[] gains, double seconds, double skipSeconds) {
        float[] signal = makeSignal(SAMPLE_RATE, seconds, frequency);
        float[] processed = signal.clone();
        TenBandEqualizer equalizer = new TenBandEqualizer(SAMPLE_RATE, 1);
        equalizer.setGains(gains);
        equalizer.process(processed);

        int skip = (int) Math.round(skipSeconds * SAMPLE_RATE);
        int length = signal.length - skip;
        double inputRms = rms(signal, 1, skip, length);
        double outputRms = rms(processed, 1, skip, length);
        return 20.0 * Math.log10(outputRms / inputRms);
    }

    private static double rms(float[] interleaved, int channels, int startFrame, int frameCount) {
        double sum = 0.0;
        int start = startFrame * channels;
        int count = frameCount * channels;
        for (int i = start; i < start + count && i < interleaved.length; i++) {
            sum += interleaved[i] * (double) interleaved[i];
        }
        return Math.sqrt(sum / Math.max(1, count));
    }
}
