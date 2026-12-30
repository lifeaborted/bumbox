package com.customdiscs.audio;

import javax.sound.sampled.AudioFormat;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Потоковый PCM-источник для слушателей чужого живого потока (станция 2×2 с антенной
 * или переносной бумбокс). Декодирует входящие блоки IMA-ADPCM на лету, держит
 * минимальный джиттер-буфер и отдаёт короткую тишину при сетевых задержках,
 * чтобы OpenAL не завершил поток раньше времени.
 */
public final class RemoteLiveAudioSource implements PcmAudioSource {
    public static final int INITIAL_BUFFER_CHUNKS = 2;
    public static final int MAX_QUEUED_CHUNKS = 12;
    private static final int TRIM_TARGET_CHUNKS = 4;
    private static final int SILENCE_SAMPLES = 1024;
    private static final int SPECTRUM_RING = 4096;
    private static final long TIMEOUT_MS = 12_000L;

    private final AudioFormat format;
    private final ArrayBlockingQueue<short[]> pcmQueue = new ArrayBlockingQueue<>(MAX_QUEUED_CHUNKS + 4);
    private final CountDownLatch initialBufferLatch = new CountDownLatch(INITIAL_BUFFER_CHUNKS);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final short[] spectrumRing = new short[SPECTRUM_RING];
    private volatile int spectrumWritePos;
    private volatile long lastChunkAtMs = System.currentTimeMillis();

    private short[] currentChunk;
    private int currentOffset;

    public RemoteLiveAudioSource(int sampleRate) {
        int safeRate = Math.clamp(sampleRate, 8000, 96000);
        this.format = new AudioFormat(safeRate, 16, 1, true, false);
    }

    public void pushAdpcmChunk(byte[] adpcm) {
        if (closed.get() || adpcm == null || adpcm.length == 0) return;
        if ((adpcm.length % ImaAdpcmCodec.BLOCK_BYTES) != 0) return;

        int blocks = adpcm.length / ImaAdpcmCodec.BLOCK_BYTES;
        short[] decoded = new short[blocks * ImaAdpcmCodec.SAMPLES_PER_BLOCK];
        short[] blockBuf = new short[ImaAdpcmCodec.SAMPLES_PER_BLOCK];
        for (int b = 0; b < blocks; b++) {
            ImaAdpcmCodec.decodeBlock(adpcm, b * ImaAdpcmCodec.BLOCK_BYTES, blockBuf, ImaAdpcmCodec.SAMPLES_PER_BLOCK);
            System.arraycopy(blockBuf, 0, decoded, b * ImaAdpcmCodec.SAMPLES_PER_BLOCK, ImaAdpcmCodec.SAMPLES_PER_BLOCK);
        }

        lastChunkAtMs = System.currentTimeMillis();
        while (pcmQueue.size() >= MAX_QUEUED_CHUNKS) {
            if (pcmQueue.size() <= TRIM_TARGET_CHUNKS) break;
            pcmQueue.poll();
        }
        pcmQueue.offer(decoded);
        initialBufferLatch.countDown();
    }

    public void awaitInitialBuffer(long timeoutMs) {
        if (closed.get()) return;
        try {
            initialBufferLatch.await(Math.max(0L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public boolean isTimedOut(long nowMs, boolean paused) {
        return !paused && (nowMs - lastChunkAtMs) > TIMEOUT_MS;
    }

    @Override
    public byte[] cover() {
        return null;
    }

    @Override
    public void spectrum(double seconds, float[] bars) {
        int wp = spectrumWritePos;
        short[] snapshot = new short[SPECTRUM_RING];
        int tail = SPECTRUM_RING - wp;
        System.arraycopy(spectrumRing, wp, snapshot, 0, tail);
        System.arraycopy(spectrumRing, 0, snapshot, tail, wp);
        double sr = format.getSampleRate();
        double endSec = Math.max(0.0, (SPECTRUM_RING - 1024) / Math.max(8000.0, sr));
        Spectrum.measure(snapshot, (int) Math.round(sr), endSec, bars);
    }

    @Override
    public AudioFormat getFormat() {
        return format;
    }

    @Override
    public ByteBuffer read(int size) throws IOException {
        if (closed.get()) {
            return ByteBuffer.allocateDirect(0);
        }
        int targetSamples = Math.max(SILENCE_SAMPLES, size / Short.BYTES);
        ByteBuffer out = ByteBuffer.allocateDirect(targetSamples * Short.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        int written = 0;

        while (written < targetSamples && !closed.get()) {
            if (currentChunk == null || currentOffset >= currentChunk.length) {
                short[] next;
                try {
                    next = pcmQueue.poll(40, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (next == null) {
                    if (closed.get()) break;
                    if (written == 0) {
                        // Короткая тишина вместо 0 байт — OpenAL не обрывает поток при джиттере
                        for (int i = 0; i < SILENCE_SAMPLES; i++) {
                            out.putShort((short) 0);
                        }
                        written = SILENCE_SAMPLES;
                    }
                    break;
                }
                currentChunk = next;
                currentOffset = 0;
            }
            int take = Math.min(targetSamples - written, currentChunk.length - currentOffset);
            int wp = spectrumWritePos;
            for (int i = 0; i < take; i++) {
                short s = currentChunk[currentOffset + i];
                out.putShort(s);
                spectrumRing[wp] = s;
                wp = (wp + 1) & (SPECTRUM_RING - 1);
            }
            spectrumWritePos = wp;
            currentOffset += take;
            written += take;
        }
        out.flip();
        return out;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            pcmQueue.clear();
            currentChunk = null;
            currentOffset = 0;
            while (initialBufferLatch.getCount() > 0) {
                initialBufferLatch.countDown();
            }
        }
    }
}
