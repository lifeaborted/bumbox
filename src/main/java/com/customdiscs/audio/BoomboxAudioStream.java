package com.customdiscs.audio;

import net.minecraft.client.sounds.AudioStream;

import javax.sound.sampled.AudioFormat;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * Поток для бумбокса: декодирует VKRA/ADPCM как обычная пластинка, затем
 * прогоняет PCM через TenBandEqualizer. Настройки читаются из неизменяемого
 * снимка; обновление ползунка не требует перезапуска трека.
 */
public final class BoomboxAudioStream implements AudioStream {
    private final AdpcmAudioStream source;
    private final TenBandEqualizer equalizer;
    private final Supplier<EqualizerState> stateSupplier;
    private long appliedRevision = Long.MIN_VALUE;
    private boolean appliedEnabled;
    private volatile boolean paused;
    private float[] scratch = new float[0];

    public BoomboxAudioStream(Path path, long startTicksOffset, Supplier<EqualizerState> stateSupplier)
            throws IOException {
        this.source = new AdpcmAudioStream(path, startTicksOffset);
        AudioFormat format = source.getFormat();
        this.equalizer = new TenBandEqualizer(
            Math.round(format.getSampleRate()), format.getChannels()
        );
        this.stateSupplier = stateSupplier;
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
    }

    public boolean isPaused() {
        return paused;
    }

    @Override
    public AudioFormat getFormat() {
        return source.getFormat();
    }

    @Override
    public ByteBuffer read(int size) throws IOException {
        if (paused) {
            int bytes = Math.max(2, size - (size & 1));
            ByteBuffer silence = ByteBuffer.allocateDirect(bytes);
            silence.limit(bytes);
            return silence;
        }

        ByteBuffer pcm = source.read(size);
        EqualizerState state = stateSupplier.get();
        float[] gains = null;
        if (state.revision() != appliedRevision) {
            gains = state.gainsDb();
            equalizer.setGains(gains);
            appliedRevision = state.revision();
        }
        appliedEnabled = state.enabled();
        if (!appliedEnabled) return pcm;

        int channels = source.getFormat().getChannels();
        int sampleCount = pcm.remaining() / Short.BYTES;
        if (sampleCount == 0) return pcm;

        if (scratch.length < sampleCount) {
            scratch = new float[sampleCount];
        }
        pcm.order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < sampleCount; i++) {
            scratch[i] = pcm.getShort(i * Short.BYTES) / 32768.0f;
        }

        equalizer.process(scratch);

        for (int i = 0; i < sampleCount; i++) {
            int value = Math.round(scratch[i] * 32768.0f);
            if (value > Short.MAX_VALUE) value = Short.MAX_VALUE;
            if (value < Short.MIN_VALUE) value = Short.MIN_VALUE;
            pcm.putShort(i * Short.BYTES, (short) value);
        }
        return pcm;
    }

    @Override
    public void close() throws IOException {
        source.close();
    }
}
