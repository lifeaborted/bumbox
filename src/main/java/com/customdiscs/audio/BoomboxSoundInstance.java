package com.customdiscs.audio;

import com.customdiscs.CustomDiscsMod;
import net.minecraft.Util;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.valueproviders.ConstantFloat;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Звук бумбокса в инвентаре. В отличие от CustomDiscSoundInstance не привязан
 * к BlockPos: позиция обновляется каждый тик и следует за владельцем.
 */
public final class BoomboxSoundInstance extends AbstractSoundInstance {
    private static final ResourceLocation STREAM_ID =
        ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "boombox_stream");

    private final Path audioFile;
    private final long startTicksOffset;
    private final Supplier<EqualizerState> stateSupplier;
    private volatile BoomboxAudioStream decoded;
    private volatile boolean paused;

    public BoomboxSoundInstance(Path audioFile, long startTicksOffset,
                                Supplier<EqualizerState> stateSupplier,
                                double x, double y, double z) {
        super(STREAM_ID, SoundSource.RECORDS, SoundInstance.createUnseededRandom());
        this.audioFile = audioFile;
        this.startTicksOffset = Math.max(0L, startTicksOffset);
        this.stateSupplier = stateSupplier;
        this.x = x;
        this.y = y;
        this.z = z;
        this.looping = false;
        this.delay = 0;
        this.volume = 1.0f;
        this.pitch = 1.0f;
        this.attenuation = Attenuation.LINEAR;
        this.relative = false;
    }

    public BoomboxAudioStream decoded() {
        return decoded;
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
        BoomboxAudioStream stream = decoded;
        if (stream != null) stream.setPaused(paused);
    }

    public void follow(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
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
            64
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
                BoomboxAudioStream stream =
                    new BoomboxAudioStream(audioFile, startTicksOffset, stateSupplier);
                stream.setPaused(paused);
                this.decoded = stream;
                return stream;
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        }, Util.backgroundExecutor());
    }
}
