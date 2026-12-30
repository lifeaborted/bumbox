// src/main/java/com/customdiscs/audio/ImaAdpcmCodec.java
package com.customdiscs.audio;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public final class ImaAdpcmCodec {
    public static final int MAGIC = 0x44414B56; // "VKAD"
    public static final int FILE_HEADER_BYTES = 12;
    public static final int SAMPLES_PER_BLOCK = 1024;
    public static final int BLOCK_BYTES = 4 + (SAMPLES_PER_BLOCK / 2); // 516 bytes
    public static final int SAMPLE_RATE = 44100;

    private static final int[] INDEX_TABLE = {
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8
    };
    private static final int[] STEP_TABLE = {
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230,
        253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963,
        1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327,
        3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487,
        12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    };

    public static byte[] encode(short[] pcm, int sampleRate) {
        int blockCount = (pcm.length + SAMPLES_PER_BLOCK - 1) / SAMPLES_PER_BLOCK;
        byte[] out = new byte[FILE_HEADER_BYTES + blockCount * BLOCK_BYTES];
        ByteBuffer hdr = ByteBuffer.wrap(out, 0, FILE_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putInt(MAGIC);
        hdr.putInt(sampleRate);
        hdr.putInt(pcm.length);

        int stepIndex = 0;
        for (int b = 0; b < blockCount; b++) {
            int offset = b * SAMPLES_PER_BLOCK;
            int count = Math.min(SAMPLES_PER_BLOCK, pcm.length - offset);
            stepIndex = encodeBlock(pcm, offset, count, out, FILE_HEADER_BYTES + b * BLOCK_BYTES, stepIndex);
        }
        return out;
    }

    /**
     * Кодирует один самодостаточный блок IMA-ADPCM (до 1024 сэмплов -> 516 байт).
     * Возвращает обновлённый stepIndex (0..88) для следующего блока.
     */
    public static int encodeBlock(short[] pcm, int pcmOffset, int sampleCount,
                                  byte[] out, int outOffset, int initialStepIndex) {
        int count = Math.max(0, Math.min(SAMPLES_PER_BLOCK, sampleCount));
        int stepIndex = Math.clamp(initialStepIndex, 0, 88);
        int predictor = count > 0 ? pcm[pcmOffset] : 0;

        out[outOffset] = (byte) (predictor & 0xFF);
        out[outOffset + 1] = (byte) ((predictor >> 8) & 0xFF);
        out[outOffset + 2] = (byte) stepIndex;
        out[outOffset + 3] = 0;

        int bytePos = outOffset + 4;
        int nibblePos = 0;
        int packed = 0;
        for (int i = 1; i < SAMPLES_PER_BLOCK; i++) {
            int sample = (i < count) ? pcm[pcmOffset + i] : predictor;
            int step = STEP_TABLE[stepIndex];
            int diff = sample - predictor;
            int nibble = 0;
            if (diff < 0) {
                nibble = 8;
                diff = -diff;
            }
            int delta = step >> 3;
            if (diff >= step) { nibble |= 4; diff -= step; delta += step; }
            if (diff >= (step >> 1)) { nibble |= 2; diff -= (step >> 1); delta += (step >> 1); }
            if (diff >= (step >> 2)) { nibble |= 1; delta += (step >> 2); }

            predictor = Math.clamp(predictor + ((nibble & 8) != 0 ? -delta : delta), -32768, 32767);
            stepIndex = Math.clamp(stepIndex + INDEX_TABLE[nibble], 0, 88);

            if ((nibblePos & 1) == 0) {
                packed = nibble & 0x0F;
            } else {
                out[bytePos++] = (byte) (packed | ((nibble & 0x0F) << 4));
            }
            nibblePos++;
        }
        out[bytePos] = (byte) packed;
        return stepIndex;
    }

    /**
     * Кодирует срез PCM в массив полных блоков IMA-ADPCM (без файлового заголовка).
     * Обновляет stepIndexHolder[0] для плавного продолжения следующего чанка.
     */
    public static byte[] encodeBlocks(short[] pcm, int offset, int sampleCount, int[] stepIndexHolder) {
        if (sampleCount <= 0) return new byte[0];
        int blockCount = (sampleCount + SAMPLES_PER_BLOCK - 1) / SAMPLES_PER_BLOCK;
        byte[] out = new byte[blockCount * BLOCK_BYTES];
        int stepIndex = (stepIndexHolder != null && stepIndexHolder.length > 0) ? stepIndexHolder[0] : 0;
        for (int b = 0; b < blockCount; b++) {
            int start = offset + b * SAMPLES_PER_BLOCK;
            int count = Math.min(SAMPLES_PER_BLOCK, sampleCount - b * SAMPLES_PER_BLOCK);
            stepIndex = encodeBlock(pcm, start, count, out, b * BLOCK_BYTES, stepIndex);
        }
        if (stepIndexHolder != null && stepIndexHolder.length > 0) {
            stepIndexHolder[0] = stepIndex;
        }
        return out;
    }

    public static void decodeBlock(byte[] block, int offset, short[] dst, int samplesToRead) {
        int predictor = (short) ((block[offset] & 0xFF) | ((block[offset + 1] & 0xFF) << 8));
        int stepIndex = Math.clamp(block[offset + 2] & 0xFF, 0, 88);
        dst[0] = (short) predictor;

        int dataStart = offset + 4;
        for (int i = 1; i < samplesToRead; i++) {
            int nibIdx = i - 1;
            int b = block[dataStart + (nibIdx >> 1)] & 0xFF;
            int nibble = ((nibIdx & 1) == 0) ? (b & 0x0F) : ((b >> 4) & 0x0F);

            int step = STEP_TABLE[stepIndex];
            int delta = step >> 3;
            if ((nibble & 4) != 0) delta += step;
            if ((nibble & 2) != 0) delta += step >> 1;
            if ((nibble & 1) != 0) delta += step >> 2;

            predictor = Math.clamp(predictor + ((nibble & 8) != 0 ? -delta : delta), -32768, 32767);
            stepIndex = Math.clamp(stepIndex + INDEX_TABLE[nibble], 0, 88);
            dst[i] = (short) predictor;
        }
    }
}
