package com.customdiscs.mixin;

import com.customdiscs.audio.AdpcmAudioStream;
import com.customdiscs.audio.BoomboxAudioStream;
import com.mojang.blaze3d.audio.Channel;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.openal.AL10;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.sound.sampled.AudioFormat;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Уменьшает размер OpenAL-буфера для BoomboxAudioStream (~80 мс вместо 1 с),
 * выполняет нативную OpenAL-паузу/возобновление и переключает бумбокс между
 * режимами "в инвентаре" (relative) и "выброшен на землю" (3D linear attenuation).
 */
@Mixin(Channel.class)
public abstract class ChannelMixin {
    @Shadow @Final private AtomicBoolean initialized;
    @Shadow private int streamingBufferSize;
    @Shadow private AudioStream stream;

    @Shadow private int getState() { throw new AssertionError(); }
    @Shadow public abstract void pause();
    @Shadow public abstract void unpause();
    @Shadow public abstract void play();
    @Shadow public abstract void stop();
    @Shadow public abstract boolean playing();
    @Shadow public abstract void setRelative(boolean relative);
    @Shadow public abstract void disableAttenuation();
    @Shadow public abstract void linearAttenuation(float maxDistance);
    @Shadow public abstract void setSelfPosition(Vec3 pos);
    @Shadow private void pumpBuffers(int count) { throw new AssertionError(); }

    @Inject(method = "attachBufferStream", at = @At("HEAD"), cancellable = true)
    private void customdiscs$attachBoomboxStream(AudioStream audioStream, CallbackInfo ci) {
        if (!(audioStream instanceof BoomboxAudioStream boombox)) return;
        this.stream = audioStream;
        applySpatial(boombox);
        AudioFormat format = audioStream.getFormat();
        int frameSize = Math.max(1, format.getFrameSize());
        int chunkBytes = Math.max(frameSize, Math.round(format.getSampleRate() * frameSize * 0.08f));
        this.streamingBufferSize = chunkBytes - (chunkBytes % frameSize);
        this.pumpBuffers(4); // 4 × 80 мс ≈ 320 мс вместо 4000 мс
        ci.cancel();
    }

    @Inject(method = "updateStream", at = @At("HEAD"), cancellable = true)
    private void customdiscs$syncBoomboxState(CallbackInfo ci) {
        if (customdiscs$isDiscStopped()) {
            this.stop();
            ci.cancel();
            return;
        }
        if (!(this.stream instanceof BoomboxAudioStream boombox)) return;
        if (!this.initialized.get()) {
            ci.cancel();
            return;
        }
        applySpatial(boombox);

        if (boombox.isPaused()) {
            if (this.playing()) {
                this.pause();
            }
            ci.cancel();
        } else {
            int state = this.getState();
            if (state == AL10.AL_PAUSED) this.unpause();
            else if (state == AL10.AL_INITIAL) this.play();
        }
    }

    @Inject(method = "unpause", at = @At("HEAD"), cancellable = true)
    private void customdiscs$blockUnpauseWhenPaused(CallbackInfo ci) {
        if (customdiscs$isDiscStopped() || (stream instanceof BoomboxAudioStream boombox && boombox.isPaused())) {
            ci.cancel();
        }
    }

    @Inject(method = "play", at = @At("HEAD"), cancellable = true)
    private void customdiscs$blockPlayWhenPaused(CallbackInfo ci) {
        if (customdiscs$isDiscStopped()) {
            this.stop();
            ci.cancel();
        } else if (stream instanceof BoomboxAudioStream boombox && boombox.isPaused()) {
            ci.cancel();
        }
    }

    @Unique
    private boolean customdiscs$isDiscStopped() {
        return stream instanceof AdpcmAudioStream disc && disc.isStopped();
    }

    private void applySpatial(BoomboxAudioStream boombox) {
        if (boombox.isWorldPositioned()) {
            this.setRelative(false);
            this.linearAttenuation(boombox.radius());
            this.setSelfPosition(new Vec3(boombox.worldX(), boombox.worldY(), boombox.worldZ()));
        } else {
            this.setRelative(true);
            this.disableAttenuation();
            this.setSelfPosition(Vec3.ZERO);
        }
    }
}
