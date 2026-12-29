package com.customdiscs.audio;

import net.minecraft.client.sounds.AudioStream;

/**
 * Общий интерфейс PCM-источника для BoomboxAudioStream (и локальные кэшированные
 * диски AdpcmAudioStream, и потоковый онлайн-декодер StreamingAudioStream).
 */
public interface PcmAudioSource extends AudioStream {
    byte[] cover();
    void spectrum(double seconds, float[] bars);
}
