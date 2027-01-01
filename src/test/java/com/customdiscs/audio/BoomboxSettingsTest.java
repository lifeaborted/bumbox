package com.customdiscs.audio;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoomboxSettingsTest {
    @Test
    void roundTripsSettings(@TempDir Path tempDir) throws Exception {
        float[] gains = {-12, -5, 0, 1, 2, 3, 4, 5, 6, 12};
        EqualizerState state = new EqualizerState(true, gains, "Custom", 99L);
        Path file = tempDir.resolve("customdiscs/boombox.json");

        BoomboxSettings.save(file, state, 0.37f);
        BoomboxSettings.Snapshot loaded = BoomboxSettings.load(file);

        assertTrue(Files.isRegularFile(file));
        assertTrue(loaded.equalizer().enabled());
        assertEquals("Custom", loaded.equalizer().preset());
        assertEquals(0.37f, loaded.volume(), 0.0001f);
        for (int i = 0; i < gains.length; i++) {
            assertEquals(gains[i], loaded.equalizer().gainDb(i), 0.0001f);
        }
    }

    @Test
    void missingOrBrokenFileFallsBackToDefaults(@TempDir Path tempDir) throws Exception {
        Path missing = tempDir.resolve("missing.json");
        BoomboxSettings.Snapshot defaults = BoomboxSettings.load(missing);
        assertFalse(defaults.equalizer().enabled());
        assertEquals("Flat", defaults.equalizer().preset());
        assertEquals(BoomboxSettings.DEFAULT_VOLUME, defaults.volume(), 0.0001f);

        Path broken = tempDir.resolve("broken.json");
        Files.writeString(broken, "{not json at all");
        BoomboxSettings.Snapshot fallback = BoomboxSettings.load(broken);
        assertFalse(fallback.equalizer().enabled());
        assertEquals("Flat", fallback.equalizer().preset());
    }

    @Test
    void loadClampsValuesWrittenByOlderOrEditedFiles(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("boombox.json");
        Files.writeString(file, """
            {
              "enabled": true,
              "preset": "Rock",
              "volume": 4.5,
              "gains": [99, -99, 1, 2, 3, 4, 5, 6, 7, 8, 9]
            }
            """);

        BoomboxSettings.Snapshot loaded = BoomboxSettings.load(file);

        assertEquals(12.0f, loaded.equalizer().gainDb(0), 0.001f);
        assertEquals(-12.0f, loaded.equalizer().gainDb(1), 0.001f);
        assertEquals(8.0f, loaded.equalizer().gainDb(9), 0.001f);
        assertEquals(1.0f, loaded.volume(), 0.001f);
        assertFalse(loaded.repeat());
        assertFalse(loaded.shuffle());
    }

    @Test
    void roundTripsRepeatAndShuffle(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("customdiscs/boombox.json");
        EqualizerState state = EqualizerState.defaults();

        BoomboxSettings.save(file, state, 0.5f, true, true);
        BoomboxSettings.Snapshot loaded = BoomboxSettings.load(file);

        assertTrue(loaded.repeat());
        assertTrue(loaded.shuffle());

        BoomboxSettings.save(file, state, 0.5f, false, true);
        BoomboxSettings.Snapshot loaded2 = BoomboxSettings.load(file);

        assertFalse(loaded2.repeat());
        assertTrue(loaded2.shuffle());
    }
}
