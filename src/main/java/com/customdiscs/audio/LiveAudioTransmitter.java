package com.customdiscs.audio;

import com.customdiscs.data.DiscTrackData;
import com.customdiscs.network.DiscNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Клиентский передатчик живого аудиопотока: неразрушающе считывает PCM из
 * ByteBuffer, накапливает блоки по 4096 сэмплов (~93 мс), сжимает их в
 * IMA-ADPCM (2064 байта) и складывает готовые сетевые пакеты в outbox.
 */
public final class LiveAudioTransmitter {
    public static final int CHUNK_BLOCKS = 4;
    public static final int CHUNK_SAMPLES = CHUNK_BLOCKS * ImaAdpcmCodec.SAMPLES_PER_BLOCK; // 4096
    public static final int CHUNK_BYTES = CHUNK_BLOCKS * ImaAdpcmCodec.BLOCK_BYTES;         // 2064
    private static final int MAX_OUTBOX_CHUNKS = 64;

    private final int streamId;
    private BukkitStationState.Queue stationQueue;
    private BukkitBoomboxSource.Bind boomboxBinding;
    private final byte sourceType;
    private final BlockPos stationPos;
    private final DiscTrackData data;

    private boolean worldDropped;
    private double x, y, z;
    private float volume;
    private boolean paused;
    private int sampleRate = ImaAdpcmCodec.SAMPLE_RATE;

    private boolean lastSentWorldDropped;
    private double lastSentX, lastSentY, lastSentZ;
    private float lastSentVolume;
    private boolean lastSentPaused;

    private boolean started;
    private final AtomicBoolean stopped = new AtomicBoolean(false);
    private final short[] accum = new short[CHUNK_SAMPLES];
    private int accumPos;
    private final int[] adpcmStep = {0};
    private int seq;
    private final ConcurrentLinkedQueue<CustomPacketPayload> outbox = new ConcurrentLinkedQueue<>();

    public LiveAudioTransmitter(int streamId, byte sourceType, BlockPos stationPos,
                                DiscTrackData data, boolean worldDropped,
                                double x, double y, double z, float volume) {
        this.streamId = streamId;
        this.sourceType = sourceType;
        this.stationPos = stationPos == null ? BlockPos.ZERO : stationPos;
        this.data = data;
        this.worldDropped = worldDropped;
        this.x = x;
        this.y = y;
        this.z = z;
        this.volume = Math.max(0.0f, Math.min(1.0f, volume));
        this.lastSentWorldDropped = this.worldDropped;
        this.lastSentX = x;
        this.lastSentY = y;
        this.lastSentZ = z;
        this.lastSentVolume = this.volume;
    }

    public int streamId() {
        return streamId;
    }

    public boolean isStopped() {
        return stopped.get();
    }

    public synchronized void setStationQueue(BukkitStationState.Queue queue) {
        stationQueue = queue;
    }

    synchronized boolean bindBukkitBoombox(String id) {
        boomboxBinding = BukkitBoomboxSource.bind(streamId, id);
        return boomboxBinding != null;
    }

    public synchronized void onFormatReady(int sampleRate) {
        if (stopped.get() || started) return;
        this.sampleRate = Math.clamp(sampleRate, 8000, 96000);
        this.started = true;
        if (boomboxBinding != null) outbox.add(boomboxBinding);
        outbox.add(new DiscNetworking.LiveAudioStartC2S(
            streamId, sourceType, stationPos, worldDropped, x, y, z, this.sampleRate, volume, data
        ));
        if (stationQueue != null) outbox.add(stationQueue);
    }

    /**
     * Считывает 16-битные LE сэмплы из pcm, не изменяя position()/limit() буфера,
     * чтобы OpenAL получил абсолютно нетронутые данные.
     */
    public synchronized void onPcm(ByteBuffer pcm) {
        if (!started || stopped.get() || pcm == null) return;
        int pos = pcm.position();
        int remainingBytes = pcm.limit() - pos;
        int sampleCount = remainingBytes / Short.BYTES;
        if (sampleCount <= 0) return;

        ByteOrder prevOrder = pcm.order();
        pcm.order(ByteOrder.LITTLE_ENDIAN);
        try {
            int idx = 0;
            while (idx < sampleCount) {
                int space = CHUNK_SAMPLES - accumPos;
                int take = Math.min(space, sampleCount - idx);
                for (int i = 0; i < take; i++) {
                    accum[accumPos + i] = pcm.getShort(pos + (idx + i) * Short.BYTES);
                }
                accumPos += take;
                idx += take;

                if (accumPos == CHUNK_SAMPLES) {
                    byte[] encoded = ImaAdpcmCodec.encodeBlocks(accum, 0, CHUNK_SAMPLES, adpcmStep);
                    accumPos = 0;
                    if (outbox.size() >= MAX_OUTBOX_CHUNKS) {
                        outbox.poll();
                    }
                    outbox.add(new DiscNetworking.LiveAudioChunkC2S(streamId, seq++, encoded));
                }
            }
        } finally {
            pcm.order(prevOrder);
        }
    }

    public synchronized void updateState(boolean worldDropped, double x, double y, double z,
                                         float volume, boolean paused) {
        float clampedVol = Math.max(0.0f, Math.min(1.0f, volume));
        this.worldDropped = worldDropped;
        this.x = x;
        this.y = y;
        this.z = z;
        this.volume = clampedVol;
        this.paused = paused;

        if (!started || stopped.get()) return;

        boolean changed = (paused != lastSentPaused)
            || (worldDropped != lastSentWorldDropped)
            || (Math.abs(clampedVol - lastSentVolume) > 0.02f);
        if (!changed && worldDropped) {
            double dx = x - lastSentX;
            double dy = y - lastSentY;
            double dz = z - lastSentZ;
            changed = (dx * dx + dy * dy + dz * dz) > 0.0625;
        }
        if (changed) {
            lastSentWorldDropped = worldDropped;
            lastSentX = x;
            lastSentY = y;
            lastSentZ = z;
            lastSentVolume = clampedVol;
            lastSentPaused = paused;
            outbox.add(new DiscNetworking.LiveAudioUpdateC2S(
                streamId, worldDropped, x, y, z, clampedVol, paused
            ));
        }
    }

    public void stop() {
        if (stopped.compareAndSet(false, true)) {
            boolean wasStarted;
            synchronized (this) {
                wasStarted = started;
            }
            if (wasStarted) {
                outbox.add(new DiscNetworking.LiveAudioStopC2S(streamId));
            }
        }
    }

    public void flush(Consumer<CustomPacketPayload> sender) {
        CustomPacketPayload pkt;
        while ((pkt = outbox.poll()) != null) {
            sender.accept(pkt);
        }
    }

    public boolean hasPending() {
        return !outbox.isEmpty();
    }
}
