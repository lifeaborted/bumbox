package com.customdiscs.audio;

import com.customdiscs.network.DiscNetworking;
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
    private final PcmAudioSource source;
    private final TenBandEqualizer equalizer;
    private final Supplier<EqualizerState> stateSupplier;
    private final LiveAudioTransmitter transmitter;
    private final int radius;
    private long appliedRevision = Long.MIN_VALUE;
    private boolean appliedEnabled;
    private volatile boolean paused;
    private volatile boolean worldPositioned;
    private volatile double worldX, worldY, worldZ;
    private float[] scratch = new float[0];

    public BoomboxAudioStream(Path path, long startTicksOffset, Supplier<EqualizerState> stateSupplier)
            throws IOException {
        this(new AdpcmAudioStream(path, startTicksOffset), stateSupplier, null);
    }

    public BoomboxAudioStream(PcmAudioSource source, Supplier<EqualizerState> stateSupplier) {
        this(source, stateSupplier, null);
    }

    public BoomboxAudioStream(PcmAudioSource source, Supplier<EqualizerState> stateSupplier,
                              LiveAudioTransmitter transmitter) {
        this(source, stateSupplier, transmitter, DiscNetworking.BOOMBOX_AUDIO_RADIUS);
    }

    public BoomboxAudioStream(PcmAudioSource source, Supplier<EqualizerState> stateSupplier,
                              LiveAudioTransmitter transmitter, int radius) {
        this.source = source;
        this.radius = radius;
        AudioFormat format = source.getFormat();
        this.equalizer = new TenBandEqualizer(
            Math.round(format.getSampleRate()), format.getChannels()
        );
        this.stateSupplier = stateSupplier;
        this.transmitter = transmitter;
        if (this.transmitter != null) {
            this.transmitter.onFormatReady(Math.round(format.getSampleRate()));
        }
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
    }

    public boolean isPaused() {
        return paused;
    }

    public void setSpatial(boolean worldPositioned, double x, double y, double z) {
        this.worldPositioned = worldPositioned;
        this.worldX = x;
        this.worldY = y;
        this.worldZ = z;
    }

    public boolean isWorldPositioned() { return worldPositioned; }
    public int radius() { return radius; }
    public double worldX() { return worldX; }
    public double worldY() { return worldY; }
    public double worldZ() { return worldZ; }

    public byte[] cover() {
        return source.cover();
    }

    public void spectrum(double seconds, float[] bars) {
        source.spectrum(seconds, bars);
    }

    @Override
    public AudioFormat getFormat() {
        return source.getFormat();
    }

    @Override
    public ByteBuffer read(int size) throws IOException {
        ByteBuffer pcm = source.read(size);
        EqualizerState state = stateSupplier.get();
        if (state.revision() != appliedRevision) {
            equalizer.setGains(state.gainsDb());
            appliedRevision = state.revision();
        }
        appliedEnabled = state.enabled();
        if (!appliedEnabled) {
            if (transmitter != null && pcm.hasRemaining()) transmitter.onPcm(pcm);
            return pcm;
        }

        int sampleCount = pcm.remaining() / Short.BYTES;
        if (sampleCount == 0) return pcm;

        if (scratch.length < sampleCount) {
            scratch = new float[sampleCount];
        }
        pcm.order(ByteOrder.LITTLE_ENDIAN);
        int base = pcm.position();
        for (int i = 0; i < sampleCount; i++) {
            scratch[i] = pcm.getShort(base + i * Short.BYTES) / 32768.0f;
        }

        equalizer.process(scratch, sampleCount);

        for (int i = 0; i < sampleCount; i++) {
            int value = Math.round(scratch[i] * 32768.0f);
            if (value > Short.MAX_VALUE) value = Short.MAX_VALUE;
            if (value < Short.MIN_VALUE) value = Short.MIN_VALUE;
            pcm.putShort(base + i * Short.BYTES, (short) value);
        }
        if (transmitter != null && pcm.hasRemaining()) transmitter.onPcm(pcm);
        return pcm;
    }

    @Override
    public void close() throws IOException {
        if (transmitter != null) transmitter.stop();
        source.close();
    }
}
