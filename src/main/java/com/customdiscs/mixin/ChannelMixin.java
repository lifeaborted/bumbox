package com.customdiscs.mixin;

import com.customdiscs.audio.BoomboxAudioStream;
import com.mojang.blaze3d.audio.Channel;
import net.minecraft.client.sounds.AudioStream;
import org.lwjgl.openal.AL10;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.sound.sampled.AudioFormat;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Уменьшает размер OpenAL-буфера для BoomboxAudioStream (~80 мс вместо 1 с),
 * чтобы изменения эквалайзера слышались почти мгновенно, и выполняет настоящую
 * OpenAL-паузу/возобновление без задержки в 4 секунды.
 */
@Mixin(Channel.class)
public abstract class ChannelMixin {
    @Shadow @Final private AtomicBoolean initialized;
    @Shadow private int streamingBufferSize;
    @Shadow private AudioStream stream;

    @Shadow private int getState() { throw new AssertionError(); }
    @Shadow public abstract void pause();
    @Shadow public abstract void unpause();
    @Shadow public abstract boolean playing();
    @Shadow private void pumpBuffers(int count) { throw new AssertionError(); }

    @Inject(method = "attachBufferStream", at = @At("HEAD"), cancellable = true)
    private void customdiscs$attachBoomboxStream(AudioStream audioStream, CallbackInfo ci) {
        if (!(audioStream instanceof BoomboxAudioStream)) return;
        this.stream = audioStream;
        AudioFormat format = audioStream.getFormat();
        int frameSize = Math.max(1, format.getFrameSize());
        int chunkBytes = Math.max(frameSize, Math.round(format.getSampleRate() * frameSize * 0.08f));
        this.streamingBufferSize = chunkBytes - (chunkBytes % frameSize);
        this.pumpBuffers(4); // 4 × 80 мс ≈ 320 мс вместо 4000 мс
        ci.cancel();
    }

    @Inject(method = "updateStream", at = @At("HEAD"), cancellable = true)
    private void customdiscs$syncBoomboxPause(CallbackInfo ci) {
        if (!(this.stream instanceof BoomboxAudioStream boombox)) return;
        if (!this.initialized.get()) {
            ci.cancel();
            return;
        }
        if (boombox.isPaused()) {
            if (this.playing()) {
                this.pause();
            }
            ci.cancel();
        } else if (this.getState() == AL10.AL_PAUSED) {
            this.unpause();
        }
    }
}
