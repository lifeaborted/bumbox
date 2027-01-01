// src/main/java/com/customdiscs/audio/CustomDiscSoundInstance.java
package com.customdiscs.audio;

import com.customdiscs.CustomDiscsMod;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.valueproviders.ConstantFloat;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.DoubleSupplier;

public final class CustomDiscSoundInstance extends AbstractSoundInstance implements TickableSoundInstance {
    private static final ResourceLocation STREAM_ID =
        ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "custom_disc_stream");

    private volatile AdpcmAudioStream decoded;
    private volatile boolean stopped;
    public AdpcmAudioStream decoded() { return decoded; }

    public void markStopped() {
        stopped = true;
    }

    @Override
    public boolean canPlaySound() {
        return !stopped;
    }

    @Override
    public boolean isStopped() {
        return stopped;
    }

    @Override
    public void tick() {
        // SoundEngine обновляет громкость канала через getVolume() после каждого тика.
    }

    @Override
    public float getVolume() {
        return volume * (float) volumeSetting.getAsDouble();
    }

    @Override
    public boolean canStartSilent() {
        return getVolume() == 0.0F;
    }

    private final Path adpcmFile;
    private final long startTicksOffset;
    private final DoubleSupplier volumeSetting;

    public CustomDiscSoundInstance(BlockPos pos, Path adpcmFile, long startTicksOffset) {
        this(new Vec3(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5), adpcmFile, startTicksOffset);
    }

    public CustomDiscSoundInstance(Vec3 soundPos, Path adpcmFile, long startTicksOffset) {
        this(soundPos, adpcmFile, startTicksOffset, () -> 1.0);
    }

    CustomDiscSoundInstance(Vec3 soundPos, Path adpcmFile, long startTicksOffset, DoubleSupplier volumeSetting) {
        super(STREAM_ID, SoundSource.RECORDS, SoundInstance.createUnseededRandom());
        this.adpcmFile = adpcmFile;
        this.startTicksOffset = Math.max(0, startTicksOffset);
        this.volumeSetting = volumeSetting;
        this.x = soundPos.x;
        this.y = soundPos.y;
        this.z = soundPos.z;
        this.looping = false;
        this.delay = 0;
        this.volume = 1.0F;
        this.pitch = 1.0F;
        this.attenuation = Attenuation.LINEAR;
        this.relative = false;
    }

    @Override
    public WeighedSoundEvents resolve(SoundManager soundManager) {
        this.sound = new Sound(
            STREAM_ID,
            ConstantFloat.of(1.0F),
            ConstantFloat.of(1.0F),
            1,
            Sound.Type.FILE,
            true,
            false,
            64
        );
        return new WeighedSoundEvents(STREAM_ID, null);
    }

    @Override
    public CompletableFuture<AudioStream> getAudioStream(SoundBufferLibrary loader, ResourceLocation id, boolean repeatInstantly) {
        return openAudioStream();
    }

    public CompletableFuture<AudioStream> openAudioStream() {
        return CompletableFuture.supplyAsync(() -> {
            if (stopped) throw new CancellationException();
            try {
                AdpcmAudioStream stream = new AdpcmAudioStream(adpcmFile, startTicksOffset, () -> stopped);
                if (stopped) {
                    stream.close();
                    throw new CancellationException();
                }
                return decoded = stream;
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }, AudioExecutors.DECODE_EXECUTOR);
    }
}
