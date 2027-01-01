// src/main/java/com/customdiscs/audio/PureJavaAudioDecoder.java
package com.customdiscs.audio;

import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.JavaLayerException;
import net.sourceforge.jaad.SampleBuffer;
import net.sourceforge.jaad.aac.Decoder;
import net.sourceforge.jaad.adts.ADTSDemultiplexer;
import net.sourceforge.jaad.mp4.MP4Container;
import net.sourceforge.jaad.mp4.MP4InputStream;
import net.sourceforge.jaad.mp4.api.AudioTrack;
import net.sourceforge.jaad.mp4.api.Frame;
import net.sourceforge.jaad.mp4.api.Movie;
import net.sourceforge.jaad.mp4.api.Track;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;

public final class PureJavaAudioDecoder {
    public static final int MAGIC_VKRA = 0x41524B56; // "VKRA" — исходный сжатый поток (без ADPCM)
    public static final int VKRA_HEADER_BYTES = 12;
    private static final int MAX_DOWNLOAD_BYTES = 25 * 1024 * 1024; // Лимит 25 МБ

    public record PreparedAudio(byte[] vkraBytes, int durationSec) {}
    public record DecodedPcm(short[] monoPcm, int sampleRate) {}

    /** Читает исходный поток, демуксит TS/fMP4 при необходимости, валидирует декодированием и упаковывает в VKRA без пережатия. */
    public static PreparedAudio prepareRawForStorage(InputStream rawStream, int maxDurationSec)
            throws IOException, InterruptedException {
        byte[] raw = readLimited(rawStream, MAX_DOWNLOAD_BYTES);
        if (raw.length < 16) throw new IOException("Пустой аудиопоток.");

        byte[] cleanPayload = normalizeContainer(raw);
        DecodedPcm decoded = decodeNativeMonoPcm(cleanPayload, maxDurationSec);
        int durationSec = Math.max(1, decoded.monoPcm().length / decoded.sampleRate());

        ByteBuffer out = ByteBuffer.allocate(VKRA_HEADER_BYTES + cleanPayload.length)
            .order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(MAGIC_VKRA);
        out.putInt(decoded.sampleRate());
        out.putInt(decoded.monoPcm().length);
        out.put(cleanPayload);
        return new PreparedAudio(out.array(), durationSec);
    }

    /** Декодирует MP3/AAC/MP4 в чистый 16-битный моно PCM на родной частоте трека (без ресемплинга). */
    public static DecodedPcm decodeNativeMonoPcm(InputStream input, int maxDurationSec)
            throws IOException, InterruptedException {
        return decodeNativeMonoPcm(readLimited(input, MAX_DOWNLOAD_BYTES), maxDurationSec);
    }

    public static DecodedPcm decodeNativeMonoPcm(byte[] raw, int maxDurationSec)
            throws IOException, InterruptedException {
        if (raw.length < 16) throw new IOException("Пустой аудиопоток.");
        MonoResampler pcm = new MonoResampler(0, maxDurationSec);

        try {
            if (MpegTsAndFmp4Demuxer.isMp4(raw)) {
                if (MpegTsAndFmp4Demuxer.isFragmentedMp4(raw)) {
                    byte[] adts = MpegTsAndFmp4Demuxer.demuxFmp4ToAdts(raw);
                    decodeAdts(new ByteArrayInputStream(adts), pcm);
                } else {
                    decodeStandardMp4(raw, pcm);
                }
            } else {
                byte[] elementary = MpegTsAndFmp4Demuxer.isMpegTs(raw)
                    ? MpegTsAndFmp4Demuxer.demuxMpegTs(raw)
                    : raw;
                decodeElementary(elementary, pcm);
            }
        } catch (JavaLayerException | IllegalArgumentException | IndexOutOfBoundsException ex) {
            throw new IOException("Не удалось декодировать аудио: " + ex.getMessage(), ex);
        }

        short[] result = pcm.toArray();
        int sr = pcm.getOutputRate();
        if (result.length == 0 || sr <= 0) throw new IOException("В потоке нет декодируемого аудио.");
        return new DecodedPcm(result, sr);
    }

    private static byte[] normalizeContainer(byte[] raw) throws IOException {
        if (MpegTsAndFmp4Demuxer.isMp4(raw)) {
            return MpegTsAndFmp4Demuxer.isFragmentedMp4(raw)
                ? MpegTsAndFmp4Demuxer.demuxFmp4ToAdts(raw)
                : raw;
        }
        return MpegTsAndFmp4Demuxer.isMpegTs(raw)
            ? MpegTsAndFmp4Demuxer.demuxMpegTs(raw)
            : raw;
    }

    public static short[] decodeToMono32kPcm(InputStream rawStream, int maxDurationSec)
            throws IOException, InterruptedException {
        byte[] raw = readLimited(rawStream, MAX_DOWNLOAD_BYTES);
        if (raw.length < 16) throw new IOException("Пустой аудиопоток.");

        MonoResampler pcm = new MonoResampler(ImaAdpcmCodec.SAMPLE_RATE, maxDurationSec);

        try {
            if (MpegTsAndFmp4Demuxer.isMp4(raw)) {
                if (MpegTsAndFmp4Demuxer.isFragmentedMp4(raw)) {
                    byte[] adts = MpegTsAndFmp4Demuxer.demuxFmp4ToAdts(raw);
                    decodeAdts(new ByteArrayInputStream(adts), pcm);
                } else {
                    decodeStandardMp4(raw, pcm); // YouTube itag 140 (M4A)
                }
            } else {
                byte[] elementary = MpegTsAndFmp4Demuxer.isMpegTs(raw)
                    ? MpegTsAndFmp4Demuxer.demuxMpegTs(raw)
                    : raw;
                decodeElementary(elementary, pcm);
            }
        } catch (JavaLayerException | IllegalArgumentException | IndexOutOfBoundsException ex) {
            throw new IOException("Не удалось декодировать аудио: " + ex.getMessage(), ex);
        }

        short[] result = pcm.toArray();
        if (result.length == 0) throw new IOException("В потоке нет декодируемого аудио.");
        return result;
    }

    private static void decodeStandardMp4(byte[] mp4Bytes, MonoResampler pcm)
            throws IOException, InterruptedException {
        MP4Container container = new MP4Container(MP4InputStream.open(new ByteArrayInputStream(mp4Bytes)));
        Movie movie = container.getMovie();
        List<Track> tracks = movie.getTracks(AudioTrack.AudioCodec.AAC);
        if (tracks.isEmpty()) throw new IOException("В MP4 нет AAC-дорожки.");

        AudioTrack track = (AudioTrack) tracks.get(0);
        Decoder decoder = Decoder.create(track.getDecoderSpecificInfo().getData());
        SampleBuffer buf = new SampleBuffer();
        buf.setBigEndian(false);

        while (track.hasMoreFrames()) {
            checkInterrupted();
            Frame frame = track.readNextFrame();
            if (frame == null) break;
            decoder.decodeFrame(frame.getData(), buf);
            emitJaadBuffer(buf, pcm);
        }
    }

    private static void decodeElementary(byte[] data, MonoResampler pcm)
            throws IOException, JavaLayerException, InterruptedException {
        int offset = skipId3AndSync(data);
        if (offset < 0 || offset + 2 > data.length) {
            throw new IOException("Не найден заголовок MP3 или AAC ADTS.");
        }
        int second = data[offset + 1] & 0xFF;
        ByteArrayInputStream in = new ByteArrayInputStream(data, offset, data.length - offset);
        if ((second & 0xF6) == 0xF0) {
            decodeAdts(in, pcm);
        } else {
            decodeMp3(in, pcm);
        }
    }

    private static void decodeMp3(InputStream in, MonoResampler pcm)
            throws JavaLayerException, IOException, InterruptedException {
        Bitstream stream = new Bitstream(new BufferedInputStream(in));
        var decoder = new javazoom.jl.decoder.Decoder();
        try {
            javazoom.jl.decoder.Header frame;
            while ((frame = stream.readFrame()) != null) {
                checkInterrupted();
                try {
                    var samples = (javazoom.jl.decoder.SampleBuffer) decoder.decodeFrame(frame, stream);
                    pcm.write(samples.getBuffer(), samples.getBufferLength(),
                        samples.getSampleFrequency(), samples.getChannelCount());
                } finally {
                    stream.closeFrame();
                }
            }
        } finally {
            stream.close();
        }
    }

    private static void decodeAdts(InputStream in, MonoResampler pcm)
            throws IOException, InterruptedException {
        ADTSDemultiplexer stream = new ADTSDemultiplexer(new BufferedInputStream(in));
        Decoder decoder = Decoder.create(stream.getDecoderInfo());
        SampleBuffer buf = new SampleBuffer();
        buf.setBigEndian(false);

        while (true) {
            checkInterrupted();
            byte[] frame;
            try {
                frame = stream.readNextFrame();
            } catch (EOFException ex) {
                return;
            }
            decoder.decodeFrame(frame, buf);
            emitJaadBuffer(buf, pcm);
        }
    }

    private static void emitJaadBuffer(SampleBuffer buf, MonoResampler pcm) throws IOException {
        byte[] bytes = buf.getData();
        if (bytes == null || bytes.length < 2) return;
        short[] samples = new short[bytes.length / 2];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples);
        pcm.write(samples, samples.length, buf.getSampleRate(), buf.getChannels());
    }

    private static int skipId3AndSync(byte[] data) {
        int pos = 0;
        while (pos + 10 <= data.length && data[pos] == 'I' && data[pos + 1] == 'D' && data[pos + 2] == '3') {
            int size = ((data[pos + 6] & 0x7F) << 21) | ((data[pos + 7] & 0x7F) << 14)
                     | ((data[pos + 8] & 0x7F) << 7)  | (data[pos + 9] & 0x7F);
            int footer = (data[pos + 3] == 4 && (data[pos + 5] & 0x10) != 0) ? 10 : 0;
            pos += 10 + size + footer;
        }
        int limit = Math.min(data.length - 1, pos + 4096);
        while (pos < limit) {
            if ((data[pos] & 0xFF) == 0xFF && (data[pos + 1] & 0xE0) == 0xE0) return pos;
            pos++;
        }
        return -1;
    }

    private static byte[] readLimited(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(256 * 1024);
        byte[] buf = new byte[32 * 1024];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (out.size() + n > maxBytes) {
                throw new IOException("Исходный файл превышает лимит 25 МБ.");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    private static final class MonoResampler {
        private int outputRate;
        private final int maxDurationSec;
        private long maxSamples;
        private short[] out = new short[44_100 * 60];
        private int written;

        private int inRate;
        private double phase;
        private boolean hasPrev;
        private double prevSample;

        // 2-полюсный ФНЧ Баттерворта при даунсэмплинге для подавления алиасинга
        private boolean useLpf;
        private double b0, b1, b2, a1, a2;
        private double x1, x2, y1, y2;

        MonoResampler(int outputRate, int maxDurationSec) {
            this.outputRate = outputRate;
            this.maxDurationSec = maxDurationSec;
            this.maxSamples = outputRate > 0 ? (long) maxDurationSec * outputRate : Long.MAX_VALUE;
        }

        int getOutputRate() {
            return outputRate;
        }

        private void configureRate(int sampleRate) {
            if (this.outputRate <= 0) {
                this.outputRate = sampleRate;
                this.maxSamples = (long) maxDurationSec * sampleRate;
            }
            this.inRate = sampleRate;
            this.phase = 0.0;
            this.hasPrev = false;
            this.x1 = this.x2 = this.y1 = this.y2 = 0.0;
            if (sampleRate > outputRate) {
                this.useLpf = true;
                double cutoff = 0.45 * outputRate;
                double omega = 2.0 * Math.PI * cutoff / sampleRate;
                double sinW = Math.sin(omega);
                double cosW = Math.cos(omega);
                double alpha = sinW / Math.sqrt(2.0);
                double a0 = 1.0 + alpha;
                this.b0 = ((1.0 - cosW) * 0.5) / a0;
                this.b1 = (1.0 - cosW) / a0;
                this.b2 = ((1.0 - cosW) * 0.5) / a0;
                this.a1 = (-2.0 * cosW) / a0;
                this.a2 = (1.0 - alpha) / a0;
            } else {
                this.useLpf = false;
            }
        }

        void write(short[] samples, int length, int sampleRate, int channels) throws IOException {
            if (sampleRate <= 0 || channels <= 0 || length % channels != 0) {
                throw new IOException("Некорректные параметры аудиопотока.");
            }
            if (inRate != sampleRate) {
                configureRate(sampleRate);
            }

            if (sampleRate == outputRate) {
                for (int i = 0; i < length; i += channels) {
                    int sum = 0;
                    for (int c = 0; c < channels; c++) sum += samples[i + c];
                    emit(sum / channels);
                }
                return;
            }

            double step = (double) sampleRate / outputRate;
            for (int i = 0; i < length; i += channels) {
                int sum = 0;
                for (int c = 0; c < channels; c++) sum += samples[i + c];
                double cur = (double) sum / channels;

                if (useLpf) {
                    double filtered = b0 * cur + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
                    x2 = x1; x1 = cur;
                    y2 = y1; y1 = filtered;
                    cur = filtered;
                }

                if (!hasPrev) {
                    prevSample = cur;
                    hasPrev = true;
                    phase = 0.0;
                    emit((int) Math.round(cur));
                    phase += step;
                } else {
                    // Интервал [0, 1] между prevSample (0) и cur (1)
                    while (phase <= 1.0) {
                        double val = prevSample + (cur - prevSample) * phase;
                        emit((int) Math.round(val));
                        phase += step;
                    }
                    phase -= 1.0;
                    prevSample = cur;
                }
            }
        }

        private void emit(int sample) throws IOException {
            if (written >= maxSamples) {
                throw new IOException("Трек длиннее допустимого лимита (15 минут).");
            }
            if (written == out.length) {
                out = Arrays.copyOf(out, out.length + (out.length >> 1));
            }
            out[written++] = (short) Math.clamp(sample, -32768, 32767);
        }

        short[] toArray() {
            return Arrays.copyOf(out, written);
        }
    }
}
