package com.customdiscs.audio;

import com.customdiscs.CustomDiscsMod;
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

import java.util.concurrent.CompletableFuture;

/**
 * 3D-экземпляр звука для приёма живого потока другого игрока (станция 2×2 или бумбокс).
 * Оборачивает RemoteLiveAudioSource в BoomboxAudioStream без transmitter (нет петли ретрансляции),
 * автоматически получая 80 мс OpenAL-буферы, паузу и пространственное затухание через ChannelMixin.
 */
public final class RemoteLiveSoundInstance extends AbstractSoundInstance implements TickableSoundInstance {
    private static final ResourceLocation STREAM_ID =
        ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "live_relay_stream");

    private final RemoteLiveAudioSource source;
    private final int radius;
    private final boolean serverDisc;
    private volatile BoomboxAudioStream decoded;
    private volatile boolean paused;
    private volatile boolean stopped;
    private volatile float targetVolume;

    public RemoteLiveSoundInstance(RemoteLiveAudioSource source,
                                   double x, double y, double z,
                                   float volume, boolean paused, int radius, boolean serverDisc) {
        super(STREAM_ID, SoundSource.RECORDS, SoundInstance.createUnseededRandom());
        this.source = source;
        this.radius = radius;
        this.serverDisc = serverDisc;
        this.x = x;
        this.y = y;
        this.z = z;
        this.targetVolume = Math.max(0.0f, Math.min(1.0f, volume));
        this.volume = listenerVolume();
        this.paused = paused;
        this.pitch = 1.0f;
        this.looping = false;
        this.delay = 0;
        this.attenuation = Attenuation.LINEAR;
        this.relative = false;
    }

    public RemoteLiveAudioSource source() {
        return source;
    }

    public boolean isPaused() {
        return paused;
    }

    public void applyUpdate(double x, double y, double z, float volume, boolean paused) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.targetVolume = Math.max(0.0f, Math.min(1.0f, volume));
        this.volume = listenerVolume();
        this.paused = paused;
        BoomboxAudioStream stream = decoded;
        if (stream != null) {
            stream.setSpatial(true, x, y, z);
            stream.setPaused(paused);
        }
    }

    public void markStopped() {
        this.stopped = true;
        this.source.close();
    }

    @Override
    public boolean isStopped() {
        return stopped;
    }

    @Override
    public void tick() {
        if (Minecraft.getInstance().player == null) {
            markStopped();
            return;
        }
        this.volume = listenerVolume();
        BoomboxAudioStream stream = decoded;
        if (stream != null) {
            stream.setSpatial(true, this.x, this.y, this.z);
            stream.setPaused(paused);
        }
    }

    private float listenerVolume() {
        return targetVolume * (serverDisc ? ClientBoomboxController.volume() : 1f);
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
        return CompletableFuture.supplyAsync(() -> {
            source.awaitInitialBuffer(2500L);
            BoomboxAudioStream stream = new BoomboxAudioStream(source,
                serverDisc && radius == 16 ? ClientBoomboxController::equalizer : EqualizerState::defaults,
                null, radius);
            stream.setSpatial(true, this.x, this.y, this.z);
            stream.setPaused(paused);
            this.decoded = stream;
            return stream;
        }, AudioExecutors.DECODE_EXECUTOR);
    }
}
