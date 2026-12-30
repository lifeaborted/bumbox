package com.customdiscs.audio;

import com.customdiscs.services.ResumableSpoolInputStream;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class StreamingReliabilityTest {

    @Test
    void spoolStreamResumesAfterPrematureEofWithRange206() throws Exception {
        byte[] expected = new byte[200_000];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) ((i * 37 + 13) & 0xFF);
        }
        int cut1 = 70_000;
        int cut2 = 140_000;
        List<Long> requestedOffsets = new ArrayList<>();
        AtomicInteger call = new AtomicInteger();

        try (InputStream in = new ResumableSpoolInputStream(offset -> {
            requestedOffsets.add(offset);
            int n = call.getAndIncrement();
            int start = (int) offset;
            int end = switch (n) {
                case 0 -> cut1;
                case 1 -> cut2;
                default -> expected.length;
            };
            byte[] slice = Arrays.copyOfRange(expected, start, end);
            return new ResumableSpoolInputStream.Response(
                new ByteArrayInputStream(slice), slice.length, n > 0, expected.length
            );
        }, 2 * 1024 * 1024)) {
            byte[] actual = in.readAllBytes();
            assertArrayEquals(expected, actual);
            assertEquals(List.of(0L, (long) cut1, (long) cut2), requestedOffsets);
        }
    }

    @Test
    void spoolStreamRecoversWhenServerIgnoresRangeAndReturns200() throws Exception {
        byte[] expected = new byte[100_000];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) ((i * 19 + 5) & 0xFF);
        }
        AtomicInteger call = new AtomicInteger();

        try (InputStream in = new ResumableSpoolInputStream(offset -> {
            if (call.getAndIncrement() == 0) {
                InputStream failing = new InputStream() {
                    int pos = 0;
                    @Override public int read() throws IOException {
                        if (pos >= 30_000) throw new IOException("simulated reset");
                        return expected[pos++] & 0xFF;
                    }
                    @Override public int read(byte[] b, int off, int len) throws IOException {
                        if (pos >= 30_000) throw new IOException("simulated reset");
                        int take = Math.min(len, 30_000 - pos);
                        System.arraycopy(expected, pos, b, off, take);
                        pos += take;
                        return take;
                    }
                };
                return new ResumableSpoolInputStream.Response(failing, expected.length, false, expected.length);
            }
            return new ResumableSpoolInputStream.Response(
                new ByteArrayInputStream(expected), expected.length, false, expected.length
            );
        }, 2 * 1024 * 1024)) {
            byte[] actual = in.readAllBytes();
            assertArrayEquals(expected, actual);
        }
    }

    @Test
    void zeroAllocNormalizerBoostsQuietSignalWithoutClipping() {
        int n = 44_100;
        short[] pcm = new short[n];
        for (int i = 0; i < n; i++) {
            pcm[i] = (short) Math.round(Math.sin(2.0 * Math.PI * 100.0 * i / 44_100.0) * 3200.0);
        }
        double beforeRms = rms(pcm);
        AudioNormalizer.normalizeAndLimit(pcm, 44_100);
        double afterRms = rms(pcm);

        assertTrue(afterRms > beforeRms * 2.0, "Expected gain boost: before=" + beforeRms + ", after=" + afterRms);
        assertTrue(afterRms < 0.35, "Normalized RMS too loud: " + afterRms);
    }

    private static double rms(short[] pcm) {
        double sum = 0.0;
        for (short s : pcm) {
            double v = s / 32768.0;
            sum += v * v;
        }
        return Math.sqrt(sum / pcm.length);
    }
}
