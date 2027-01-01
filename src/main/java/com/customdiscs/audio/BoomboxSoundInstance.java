package com.customdiscs.audio;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.network.DiscNetworking;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.valueproviders.ConstantFloat;
import net.minecraft.world.entity.player.Player;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Звук переносного бумбокса и онлайн-стрима станции: пока лежит в инвентаре — привязан
 * к игроку (relative=true), при выбрасывании на землю — 3D-источник звука в точке ItemEntity.
 */
public final class BoomboxSoundInstance extends AbstractSoundInstance implements TickableSoundInstance {
    @FunctionalInterface
    public interface SourceFactory {
        PcmAudioSource open() throws IOException;
    }

    private static final ResourceLocation STREAM_ID =
        ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "boombox_stream");

    private final SourceFactory sourceFactory;
    private final Supplier<EqualizerState> stateSupplier;
    private final LiveAudioTransmitter transmitter;
    private final int radius;
    private volatile BoomboxAudioStream decoded;
    private volatile boolean paused;
    private volatile boolean stopped;
    private volatile boolean worldPositioned;

    public BoomboxSoundInstance(Path audioFile, long startTicksOffset,
                                Supplier<EqualizerState> stateSupplier,
                                double x, double y, double z) {
        this(() -> new AdpcmAudioStream(audioFile, Math.max(0L, startTicksOffset)), stateSupplier, null);
    }

    public BoomboxSoundInstance(Path audioFile, long startTicksOffset,
                                Supplier<EqualizerState> stateSupplier,
                                double x, double y, double z,
                                LiveAudioTransmitter transmitter) {
        this(() -> new AdpcmAudioStream(audioFile, Math.max(0L, startTicksOffset)), stateSupplier, transmitter);
    }

    public BoomboxSoundInstance(SourceFactory sourceFactory, Supplier<EqualizerState> stateSupplier) {
        this(sourceFactory, stateSupplier, null);
    }

    public BoomboxSoundInstance(SourceFactory sourceFactory, Supplier<EqualizerState> stateSupplier,
                                LiveAudioTransmitter transmitter) {
        this(sourceFactory, stateSupplier, transmitter, DiscNetworking.BOOMBOX_AUDIO_RADIUS);
    }

    public BoomboxSoundInstance(SourceFactory sourceFactory, Supplier<EqualizerState> stateSupplier,
                                LiveAudioTransmitter transmitter, int radius) {
        super(STREAM_ID, SoundSource.RECORDS, SoundInstance.createUnseededRandom());
        this.sourceFactory = sourceFactory;
        this.stateSupplier = stateSupplier;
        this.transmitter = transmitter;
        this.radius = radius;
        this.x = 0.0;
        this.y = 0.0;
        this.z = 0.0;
        this.looping = false;
        this.delay = 0;
        this.volume = 1.0f;
        this.pitch = 1.0f;
        this.attenuation = Attenuation.NONE;
        this.relative = true;
    }

    public BoomboxAudioStream decoded() {
        return decoded;
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
        BoomboxAudioStream stream = decoded;
        if (stream != null) {
            stream.setSpatial(worldPositioned, this.x, this.y, this.z);
            stream.setPaused(paused);
        }
    }

    public boolean isPaused() {
        return paused;
    }

    public boolean isWorldPositioned() {
        return worldPositioned;
    }

    public double targetX() { return this.x; }
    public double targetY() { return this.y; }
    public double targetZ() { return this.z; }

    public void setPersonal() {
        this.worldPositioned = false;
        this.relative = true;
        this.attenuation = Attenuation.NONE;
        this.x = 0.0;
        this.y = 0.0;
        this.z = 0.0;
        BoomboxAudioStream stream = decoded;
        if (stream != null) stream.setSpatial(false, 0.0, 0.0, 0.0);
    }

    public void setWorldPosition(double x, double y, double z) {
        this.worldPositioned = true;
        this.relative = false;
        this.attenuation = Attenuation.LINEAR;
        this.x = x;
        this.y = y;
        this.z = z;
        BoomboxAudioStream stream = decoded;
        if (stream != null) stream.setSpatial(true, x, y, z);
    }

    public void markStopped() {
        this.stopped = true;
        if (this.transmitter != null) {
            this.transmitter.stop();
        }
    }

    @Override
    public boolean isStopped() {
        return stopped;
    }

    @Override
    public void tick() {
        Player player = Minecraft.getInstance().player;
        if (player == null) {
            this.stopped = true;
            return;
        }
        this.volume = ClientBoomboxController.volume();
        BoomboxAudioStream stream = decoded;
        if (stream != null) {
            stream.setSpatial(worldPositioned, this.x, this.y, this.z);
            stream.setPaused(paused);
        }
    }

    public void setBoomboxVolume(float value) {
        this.volume = Math.max(0.0f, Math.min(1.0f, value));
    }

    @Override
    public WeighedSoundEvents resolve(SoundManager soundManager) {
        this.sound = new Sound(
            STREAM_ID,
            ConstantFloat.of(1.0f),
            ConstantFloat.of(1.0f),
            1,
            Sound.Type.FILE,
            true,
            false,
            radius
        );
        return new WeighedSoundEvents(STREAM_ID, null);
    }

    @Override
    public CompletableFuture<AudioStream> getAudioStream(SoundBufferLibrary loader, ResourceLocation id,
                                                         boolean repeatInstantly) {
        return openAudioStream();
    }

    public CompletableFuture<AudioStream> openAudioStream() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                PcmAudioSource src = sourceFactory.open();
                BoomboxAudioStream stream = new BoomboxAudioStream(src, stateSupplier, transmitter, radius);
                stream.setSpatial(worldPositioned, this.x, this.y, this.z);
                stream.setPaused(paused);
                this.decoded = stream;
                return stream;
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        }, AudioExecutors.DECODE_EXECUTOR);
    }
}
