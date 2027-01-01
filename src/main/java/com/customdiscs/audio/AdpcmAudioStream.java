// src/main/java/com/customdiscs/audio/AdpcmAudioStream.java
package com.customdiscs.audio;

import com.customdiscs.data.DiscTrackData;
import net.minecraft.client.sounds.AudioStream;

import javax.sound.sampled.AudioFormat;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;

public class AdpcmAudioStream implements PcmAudioSource {
    private static final ByteBuffer EMPTY_DIRECT = ByteBuffer.allocateDirect(0);
    private static final int DIRECT_POOL_SIZE = 4;

    private final AudioFormat format;
    private final int totalSamples;
    private final BooleanSupplier stopped;
    private int currentSample;
    private final ByteBuffer[] directPool = new ByteBuffer[DIRECT_POOL_SIZE];
    private int directPoolCursor;

    // Режим VKRA: чистый 16-битный PCM, декодированный из исходного MP3/AAC без пережатия
    private final short[] rawPcm;
    private byte[] cover;
    public byte[] cover() { return cover; }

    public void spectrum(double seconds, float[] bars) {
        if (rawPcm != null) Spectrum.measure(rawPcm, (int)format.getSampleRate(), seconds, bars);
    }

    // Режим VKAD (обратная совместимость со старыми дисками в кэше)
    private final RandomAccessFile adpcmFile;
    private final byte[] blockBuf;
    private final short[] pcmBlock;

    public AdpcmAudioStream(Path path, long startTicksOffset) throws IOException {
        this(path, startTicksOffset, () -> false);
    }

    AdpcmAudioStream(PureJavaAudioDecoder.DecodedPcm decoded) {
        stopped = () -> false;
        rawPcm = decoded.monoPcm();
        totalSamples = rawPcm.length;
        format = new AudioFormat(decoded.sampleRate(), 16, 1, true, false);
        adpcmFile = null;
        blockBuf = null;
        pcmBlock = null;
    }

    AdpcmAudioStream(Path path, long startTicksOffset, BooleanSupplier stopped) throws IOException {
        this.stopped = stopped;
        RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r");
        try {
            byte[] hdr = new byte[ImaAdpcmCodec.FILE_HEADER_BYTES];
            raf.readFully(hdr);
            ByteBuffer hb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
            int magic = hb.getInt();
            int sampleRate = hb.getInt();
            int headerSamples = hb.getInt();

            if (magic == PureJavaAudioDecoder.MAGIC_VKRA) {
                long remaining = raf.length() - PureJavaAudioDecoder.VKRA_HEADER_BYTES;
                if (remaining <= 0 || remaining > 26L * 1024 * 1024) {
                    throw new IOException("Некорректный размер VKRA-файла");
                }
                cover = CoverArt.readFooter(raf);
                remaining -= CoverArt.trailerSize(raf);
                if (remaining <= 0) {
                    throw new IOException("Некорректный размер аудиоданных в VKRA-файле");
                }
                byte[] encoded = new byte[(int) remaining];
                raf.readFully(encoded);
                raf.close();
                raf = null;

                long decodeStart = PerfMonitor.start();
                PureJavaAudioDecoder.DecodedPcm decoded;
                try {
                    decoded = PureJavaAudioDecoder.decodeNativeMonoPcm(encoded, DiscTrackData.MAX_DURATION_SEC);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Декодирование прервано", e);
                }
                AudioNormalizer.normalizeAndLimit(decoded.monoPcm(), decoded.sampleRate());
                PerfMonitor.check("vkra-decode", decodeStart, 200.0,
                    "bytes=" + encoded.length + ", samples=" + decoded.monoPcm().length);

                this.rawPcm = decoded.monoPcm();
                this.totalSamples = this.rawPcm.length;
                this.format = new AudioFormat(decoded.sampleRate(), 16, 1, true, false);
                this.currentSample = (int) Math.min(this.totalSamples, (startTicksOffset * decoded.sampleRate()) / 20L);
                this.adpcmFile = null;
                this.blockBuf = null;
                this.pcmBlock = null;
            } else if (magic == ImaAdpcmCodec.MAGIC) {
                this.rawPcm = null;
                this.adpcmFile = raf;
                raf = null;
                this.blockBuf = new byte[ImaAdpcmCodec.BLOCK_BYTES];
                this.pcmBlock = new short[ImaAdpcmCodec.SAMPLES_PER_BLOCK];
                this.totalSamples = headerSamples;
                this.format = new AudioFormat(sampleRate, 16, 1, true, false);

                int targetSample = (int) Math.min(totalSamples, (startTicksOffset * sampleRate) / 20L);
                int blockIndex = targetSample / ImaAdpcmCodec.SAMPLES_PER_BLOCK;
                this.currentSample = blockIndex * ImaAdpcmCodec.SAMPLES_PER_BLOCK;
                this.adpcmFile.seek(ImaAdpcmCodec.FILE_HEADER_BYTES + (long) blockIndex * ImaAdpcmCodec.BLOCK_BYTES);
            } else {
                throw new IOException("Неизвестный формат аудиокэша: 0x" + Integer.toHexString(magic));
            }
        } finally {
            if (raf != null) {
                try { raf.close(); } catch (IOException ignored) {}
            }
        }
    }

    @Override
    public AudioFormat getFormat() {
        return format;
    }

    public boolean isStopped() {
        return stopped.getAsBoolean();
    }

    private ByteBuffer borrowDirect(int bytes) {
        int slot = directPoolCursor;
        directPoolCursor = (directPoolCursor + 1) & (DIRECT_POOL_SIZE - 1);
        ByteBuffer buf = directPool[slot];
        if (buf == null || buf.capacity() < bytes) {
            buf = ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN);
            directPool[slot] = buf;
        } else {
            buf.clear();
            buf.order(ByteOrder.LITTLE_ENDIAN);
        }
        return buf;
    }

    @Override
    public ByteBuffer read(int size) throws IOException {
        if (isStopped() || currentSample >= totalSamples) {
            return EMPTY_DIRECT.slice();
        }

        if (rawPcm != null) {
            int maxSamples = Math.max(1024, size / 2);
            int count = Math.min(maxSamples, totalSamples - currentSample);
            ByteBuffer out = borrowDirect(count * 2);
            for (int i = 0; i < count; i++) {
                out.putShort(rawPcm[currentSample + i]);
            }
            currentSample += count;
            out.flip();
            return out;
        }

        int blocks = Math.max(1, size / (ImaAdpcmCodec.SAMPLES_PER_BLOCK * 2));
        ByteBuffer out = borrowDirect(blocks * ImaAdpcmCodec.SAMPLES_PER_BLOCK * 2);

        for (int b = 0; b < blocks && currentSample < totalSamples; b++) {
            int toRead = Math.min(ImaAdpcmCodec.SAMPLES_PER_BLOCK, totalSamples - currentSample);
            adpcmFile.readFully(blockBuf);
            ImaAdpcmCodec.decodeBlock(blockBuf, 0, pcmBlock, toRead);
            for (int i = 0; i < toRead; i++) {
                out.putShort(pcmBlock[i]);
            }
            currentSample += toRead;
        }
        out.flip();
        return out;
    }

    @Override
    public void close() throws IOException {
        if (adpcmFile != null) {
            adpcmFile.close();
        }
    }
}
