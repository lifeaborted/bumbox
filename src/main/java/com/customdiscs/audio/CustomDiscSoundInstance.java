// src/main/java/com/customdiscs/audio/CustomDiscSoundInstance.java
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
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.valueproviders.ConstantFloat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

public class CustomDiscSoundInstance extends AbstractSoundInstance {
    private static final ResourceLocation STREAM_ID =
        ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "custom_disc_stream");

    private volatile AdpcmAudioStream decoded;
    public AdpcmAudioStream decoded() { return decoded; }

    private final Path adpcmFile;
    private final long startTicksOffset;

    public CustomDiscSoundInstance(BlockPos pos, Path adpcmFile, long startTicksOffset) {
        super(STREAM_ID, SoundSource.RECORDS, SoundInstance.createUnseededRandom());
        this.adpcmFile = adpcmFile;
        this.startTicksOffset = Math.max(0, startTicksOffset);
        this.x = pos.getX() + 0.5;
        this.y = pos.getY() + 0.5;
        this.z = pos.getZ() + 0.5;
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
            try {
                return decoded = new AdpcmAudioStream(adpcmFile, startTicksOffset);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }, Util.backgroundExecutor());
    }
}
