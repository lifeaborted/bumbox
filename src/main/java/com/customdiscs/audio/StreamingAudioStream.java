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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFormat;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Потоковый in-memory декодер для мгновенного онлайн-воспроизведения (как
 * MiniaudioEngine::DecodeLoop в VKAudioPlayer): читает HTTP/HLS-поток и
 * декодирует MP3 / AAC ADTS покадрово на фоновом виртуальном потоке, отдавая
 * первый звук в OpenAL уже через ~0.3–0.8 с вместо ожидания скачивания всего файла.
 */
public final class StreamingAudioStream implements PcmAudioSource {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private static final short[] EOF_SENTINEL = new short[0];
    private static final int QUEUE_CAPACITY = 120; // ~3 сек декодированного PCM вперёд
    private static final int PACING_THRESHOLD = 30;
    private static final int MAX_CORRUPT_MP3_FRAMES = 16;
    private static final int SILENCE_SAMPLES = 1024;
    private static final int SPECTRUM_RING = 4096;
    private static final int MAX_MP4_BYTES = 25 * 1024 * 1024;

    private final InputStream rawInput;
    private final ArrayBlockingQueue<short[]> pcmQueue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final CountDownLatch formatReady = new CountDownLatch(1);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Thread decoderThread;

    private volatile AudioFormat format = new AudioFormat(44100, 16, 1, true, false);
    private volatile IOException initError;
    private volatile byte[] coverRgb;

    // Остаток текущего декодированного PCM-фрейма для read()
    private short[] currentChunk;
    private int currentOffset;
    private boolean reachedEof;

    private static final ByteBuffer EMPTY_DIRECT = ByteBuffer.allocateDirect(0);
    private static final int DIRECT_POOL_SIZE = 4;

    // Кольцевой буфер последних сэмплов для живого FFT-спектра в HUD (без аллокаций на Render Thread)
    private final short[] spectrumRing = new short[SPECTRUM_RING];
    private final short[] spectrumSnapshot = new short[SPECTRUM_RING];
    private volatile int spectrumWritePos;

    // Пул из 4 DirectByteBuffer — исключает постоянные off-heap аллокации 12.5 раз/сек
    private final ByteBuffer[] directPool = new ByteBuffer[DIRECT_POOL_SIZE];
    private int directPoolCursor;

    // Мягкая потоковая нормализация (RMS-оценка + tanh-лимитер без ожидания конца трека)
    private double runningPower = 0.04;

    public StreamingAudioStream(InputStream rawInput) throws IOException {
        this.rawInput = rawInput;
        this.decoderThread = AudioExecutors.startDecodeThread("customdiscs-stream-decode", this::decodeLoop);

        // Ждём только пока декодируются первые кадры и станет известна частота дискретизации
        try {
            if (!formatReady.await(20, TimeUnit.SECONDS)) {
                close();
                throw new IOException("Таймаут запуска аудиопотока");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            close();
            throw new IOException("Ожидание аудиопотока прервано", e);
        }
        if (initError != null) {
            close();
            throw initError;
        }
    }

    public void setCoverRgb(byte[] rgb64) {
        this.coverRgb = rgb64;
    }

    @Override
    public byte[] cover() {
        return coverRgb;
    }

    @Override
    public void spectrum(double seconds, float[] bars) {
        int wp = spectrumWritePos;
        int tail = SPECTRUM_RING - wp;
        System.arraycopy(spectrumRing, wp, spectrumSnapshot, 0, tail);
        System.arraycopy(spectrumRing, 0, spectrumSnapshot, tail, wp);
        double sr = format.getSampleRate();
        double endSec = Math.max(0.0, (SPECTRUM_RING - 1024) / Math.max(8000.0, sr));
        Spectrum.measure(spectrumSnapshot, (int) Math.round(sr), endSec, bars);
    }

    @Override
    public AudioFormat getFormat() {
        return format;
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
        if (closed.get() || reachedEof) {
            return EMPTY_DIRECT.slice();
        }
        long t0 = PerfMonitor.start();
        int targetSamples = Math.max(1024, size / 2);
        ByteBuffer out = borrowDirect(targetSamples * 2);
        int written = 0;

        while (written < targetSamples && !closed.get()) {
            if (currentChunk == null || currentOffset >= currentChunk.length) {
                short[] next;
                try {
                    next = pcmQueue.poll(80, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (next == null) {
                    if (closed.get() || !decoderThread.isAlive()) {
                        reachedEof = true;
                        break;
                    }
                    // Если часть данных уже собрана, отдаём OpenAL без лишнего ожидания;
                    // иначе отдаём короткую тишину, чтобы OpenAL не оборвал поток раньше времени.
                    if (written == 0) {
                        PerfMonitor.note("stream-underrun", "pcmQueue пуст — вставлена короткая тишина");
                        for (int i = 0; i < SILENCE_SAMPLES; i++) {
                            out.putShort((short) 0);
                        }
                        written = SILENCE_SAMPLES;
                    }
                    break;
                }
                if (next == EOF_SENTINEL) {
                    reachedEof = true;
                    break;
                }
                currentChunk = next;
                currentOffset = 0;
            }
            int avail = currentChunk.length - currentOffset;
            int take = Math.min(targetSamples - written, avail);
            int wp = spectrumWritePos;
            for (int i = 0; i < take; i++) {
                short s = currentChunk[currentOffset + i];
                out.putShort(s);
                spectrumRing[wp] = s;
                wp = (wp + 1) & (SPECTRUM_RING - 1);
            }
            spectrumWritePos = wp;
            currentOffset += take;
            written += take;
        }
        out.flip();
        PerfMonitor.check("stream-read", t0, 35.0, "samples=" + written);
        return out;
    }

    @Override
    public void close() throws IOException {
        if (closed.compareAndSet(false, true)) {
            decoderThread.interrupt();
            pcmQueue.clear();
            try {
                rawInput.close();
            } catch (IOException ignored) {}
            formatReady.countDown();
        }
    }

    private void decodeLoop() {
        try {
            // Читаем небольшой пролог (до 16 КБ) для определения формата: MP4 / MPEG-TS / ADTS / MP3
            byte[] probe = readProbe(rawInput, 16 * 1024);
            if (probe.length < 16) {
                initError = new IOException("Пустой сетевой аудиопоток");
                return;
            }

            if (MpegTsAndFmp4Demuxer.isMp4(probe)) {
                // Non-HLS MP4 (например YouTube itag 140): дочитываем и декодируем в один проход
                byte[] fullMp4 = readRemainder(probe, rawInput, MAX_MP4_BYTES);
                if (MpegTsAndFmp4Demuxer.isFragmentedMp4(fullMp4)) {
                    byte[] adts = MpegTsAndFmp4Demuxer.demuxFmp4ToAdts(fullMp4);
                    decodeAdtsProgressive(new ByteArrayInputStream(adts));
                } else {
                    decodeStandardMp4Progressive(fullMp4);
                }
                return;
            }

            if (MpegTsAndFmp4Demuxer.isMpegTs(probe)) {
                // Если поток пришёл в виде сырого MPEG-TS (редко; HLS-стример уже демуксит сегменты)
                byte[] fullTs = readRemainder(probe, rawInput, MAX_MP4_BYTES);
                byte[] elem = MpegTsAndFmp4Demuxer.demuxMpegTs(fullTs);
                decodeElementaryProgressive(elem, new ByteArrayInputStream(new byte[0]));
                return;
            }

            decodeElementaryProgressive(probe, rawInput);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError vme && !(ex instanceof StackOverflowError)) {
                throw vme;
            }
            if (ex instanceof Error) {
                LOGGER.error("StreamingAudioStream: fatal decoder error", ex);
            }
            if (!closed.get()) {
                if (formatReady.getCount() > 0) {
                    String detail = ex.getMessage() != null && !ex.getMessage().isBlank()
                        ? ex.getClass().getSimpleName() + ": " + ex.getMessage()
                        : ex.getClass().getSimpleName();
                    initError = ex instanceof IOException io
                        ? io
                        : new IOException("Ошибка потокового декодера: " + detail, ex);
                } else if (!(ex instanceof Error)) {
                    LOGGER.warn("Streaming decode ended unexpectedly: {}", ex.getMessage());
                }
            }
        } finally {
            formatReady.countDown();
            if (!closed.get()) {
                try { pcmQueue.put(EOF_SENTINEL); } catch (InterruptedException ignored) {}
            }
            try { rawInput.close(); } catch (IOException ignored) {}
        }
    }

    private void decodeElementaryProgressive(byte[] probe, InputStream rest)
            throws IOException, JavaLayerException, InterruptedException {
        int pos = 0;
        // Пропускаем ID3v2-заголовок, если он есть в начале MP3 (может быть больше 16 КБ из-за встроенной обложки!)
        while (pos + 10 <= probe.length && probe[pos] == 'I' && probe[pos + 1] == 'D' && probe[pos + 2] == '3') {
            int size = ((probe[pos + 6] & 0x7F) << 21) | ((probe[pos + 7] & 0x7F) << 14)
                     | ((probe[pos + 8] & 0x7F) << 7)  | (probe[pos + 9] & 0x7F);
            int footer = (probe[pos + 3] == 4 && (probe[pos + 5] & 0x10) != 0) ? 10 : 0;
            int totalTag = 10 + size + footer;
            int remainingInProbe = probe.length - pos;
            if (totalTag <= remainingInProbe) {
                pos += totalTag;
            } else {
                long toSkip = totalTag - remainingInProbe;
                skipFully(rest, toSkip);
                probe = readProbe(rest, 8 * 1024);
                pos = 0;
            }
        }

        int sync = -1;
        for (int i = pos; i + 1 < probe.length; i++) {
            if ((probe[i] & 0xFF) == 0xFF && (probe[i + 1] & 0xE0) == 0xE0) {
                sync = i;
                break;
            }
        }
        if (sync < 0) {
            throw new IOException("Не найден синхрозаголовок MP3/AAC в потоке");
        }

        int second = probe[sync + 1] & 0xFF;
        InputStream combined = new BufferedInputStream(
            new SequenceInputStream(
                new ByteArrayInputStream(probe, sync, probe.length - sync),
                rest
            ),
            32 * 1024
        );

        if ((second & 0xF6) == 0xF0) {
            decodeAdtsProgressive(combined);
        } else {
            decodeMp3Progressive(combined);
        }
    }

    private void decodeMp3Progressive(InputStream in) throws JavaLayerException, InterruptedException {
        Bitstream stream = new Bitstream(in);
        var decoder = new javazoom.jl.decoder.Decoder();
        int prebufferFrames = 0;
        int corruptFrames = 0;
        try {
            javazoom.jl.decoder.Header frame;
            while (!closed.get() && (frame = stream.readFrame()) != null) {
                try {
                    var samples = (javazoom.jl.decoder.SampleBuffer) decoder.decodeFrame(frame, stream);
                    corruptFrames = 0;
                    int sr = samples.getSampleFrequency();
                    int ch = samples.getChannelCount();
                    int len = samples.getBufferLength();
                    if (sr > 0 && ch > 0 && len > 0) {
                        if (prebufferFrames == 0) {
                            this.format = new AudioFormat(sr, 16, 1, true, false);
                        }
                        short[] mono = downmixAndLimit(samples.getBuffer(), len, ch);
                        pcmQueue.put(mono);
                        prebufferFrames++;
                        if (prebufferFrames == 10) {
                            formatReady.countDown();
                        }
                        paceIfBuffered();
                    }
                } catch (JavaLayerException | RuntimeException frameErr) {
                    corruptFrames++;
                    LOGGER.debug("StreamingAudioStream: skipped corrupt MP3 frame ({}/{})", corruptFrames, MAX_CORRUPT_MP3_FRAMES);
                    if (corruptFrames >= MAX_CORRUPT_MP3_FRAMES) {
                        throw frameErr;
                    }
                } finally {
                    stream.closeFrame();
                }
            }
        } finally {
            try { stream.close(); } catch (Exception ignored) {}
            if (prebufferFrames > 0) formatReady.countDown();
        }
    }

    private void decodeAdtsProgressive(InputStream in) throws IOException, InterruptedException {
        ADTSDemultiplexer demux = new ADTSDemultiplexer(in);
        Decoder decoder = Decoder.create(demux.getDecoderInfo());
        SampleBuffer buf = new SampleBuffer();
        buf.setBigEndian(false);
        int prebufferFrames = 0;

        while (!closed.get()) {
            byte[] frame;
            try {
                frame = demux.readNextFrame();
            } catch (EOFException e) {
                break;
            }
            if (frame == null || frame.length == 0) continue;
            decoder.decodeFrame(frame, buf);
            byte[] bytes = buf.getData();
            if (bytes == null || bytes.length < 2) continue;
            int sr = buf.getSampleRate();
            int ch = buf.getChannels();
            if (sr <= 0 || ch <= 0) continue;
            if (prebufferFrames == 0) {
                this.format = new AudioFormat(sr, 16, 1, true, false);
            }
            short[] raw = new short[bytes.length / 2];
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(raw);
            pcmQueue.put(downmixAndLimit(raw, raw.length, ch));
            prebufferFrames++;
            if (prebufferFrames == 10) {
                formatReady.countDown();
            }
            paceIfBuffered();
        }
        if (prebufferFrames > 0) formatReady.countDown();
    }

    private void decodeStandardMp4Progressive(byte[] mp4Bytes) throws IOException, InterruptedException {
        MP4Container container = new MP4Container(MP4InputStream.open(new ByteArrayInputStream(mp4Bytes)));
        Movie movie = container.getMovie();
        List<Track> tracks = movie.getTracks(AudioTrack.AudioCodec.AAC);
        if (tracks.isEmpty()) throw new IOException("В MP4 нет AAC-дорожки");

        AudioTrack track = (AudioTrack) tracks.get(0);
        Decoder decoder = Decoder.create(track.getDecoderSpecificInfo().getData());
        SampleBuffer buf = new SampleBuffer();
        buf.setBigEndian(false);
        int prebufferFrames = 0;

        while (!closed.get() && track.hasMoreFrames()) {
            Frame frame = track.readNextFrame();
            if (frame == null) break;
            decoder.decodeFrame(frame.getData(), buf);
            byte[] bytes = buf.getData();
            if (bytes == null || bytes.length < 2) continue;
            int sr = buf.getSampleRate();
            int ch = buf.getChannels();
            if (sr <= 0 || ch <= 0) continue;
            if (prebufferFrames == 0) {
                this.format = new AudioFormat(sr, 16, 1, true, false);
            }
            short[] raw = new short[bytes.length / 2];
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(raw);
            pcmQueue.put(downmixAndLimit(raw, raw.length, ch));
            prebufferFrames++;
            if (prebufferFrames == 10) {
                formatReady.countDown();
            }
            paceIfBuffered();
        }
        if (prebufferFrames > 0) formatReady.countDown();
    }

    private void paceIfBuffered() throws InterruptedException {
        if (formatReady.getCount() == 0 && pcmQueue.size() >= PACING_THRESHOLD) {
            Thread.sleep(6L);
        }
    }

    private short[] downmixAndLimit(short[] src, int len, int channels) {
        int frames = len / channels;
        short[] mono = new short[frames];
        double frameEnergy = 0.0;
        for (int i = 0; i < frames; i++) {
            int sum = 0;
            int base = i * channels;
            for (int c = 0; c < channels; c++) sum += src[base + c];
            double sample = (sum / (double) channels) / 32768.0;
            frameEnergy += sample * sample;
            mono[i] = (short) (sum / channels);
        }
        double meanSq = frames > 0 ? (frameEnergy / frames) : 0.04;
        if (meanSq > 1e-4) {
            runningPower = runningPower * 0.96 + meanSq * 0.04;
        }
        double rms = Math.sqrt(Math.max(1e-4, runningPower));
        double gain = Math.clamp(0.24 / rms, 0.55, 1.45);
        for (int i = 0; i < frames; i++) {
            double x = (mono[i] / 32768.0) * gain;
            if (Math.abs(x) > 0.85) {
                x = Math.signum(x) * (0.85 + 0.145 * Math.tanh((Math.abs(x) - 0.85) / 0.145));
            }
            mono[i] = (short) Math.clamp(Math.round(x * 32767.0), -32768, 32767);
        }
        return mono;
    }

    private static byte[] readProbe(InputStream in, int target) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(target);
        byte[] buf = new byte[4096];
        while (out.size() < target) {
            int n = in.read(buf, 0, Math.min(buf.length, target - out.size()));
            if (n < 0) break;
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static byte[] readRemainder(byte[] prefix, InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(prefix.length, 256 * 1024));
        out.write(prefix);
        byte[] buf = new byte[32 * 1024];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (out.size() + n > maxBytes) {
                throw new IOException("Поток превысил лимит 25 МБ");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static void skipFully(InputStream in, long bytes) throws IOException {
        byte[] skipBuf = new byte[8192];
        long left = bytes;
        while (left > 0) {
            int n = in.read(skipBuf, 0, (int) Math.min(skipBuf.length, left));
            if (n < 0) break;
            left -= n;
        }
    }
}
