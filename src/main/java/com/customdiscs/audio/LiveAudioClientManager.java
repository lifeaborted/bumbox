package com.customdiscs.audio;

import com.customdiscs.data.DiscTrackData;
import com.customdiscs.network.DiscNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.Iterator;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Клиентский менеджер исходящего и входящего живого аудио (бумбокс + онлайн-эфир станции 2×2).
 * Управляет одним активным LiveAudioTransmitter и картой удалённых RemoteLiveSoundInstance.
 */
public final class LiveAudioClientManager {
    private static final AtomicInteger NEXT_STREAM_ID = new AtomicInteger(1);
    private static volatile LiveAudioTransmitter activeTx;
    private static final Queue<LiveAudioTransmitter> DRAINING_TX = new ConcurrentLinkedQueue<>();
    private static final Map<Integer, RemoteLiveSoundInstance> REMOTE = new ConcurrentHashMap<>();

    private LiveAudioClientManager() {}

    public static LiveAudioTransmitter beginBoomboxTransmit(DiscTrackData data, boolean worldDropped,
                                                            double x, double y, double z, float volume) {
        stopTransmit();
        LiveAudioTransmitter tx = new LiveAudioTransmitter(
            NEXT_STREAM_ID.getAndIncrement(),
            DiscNetworking.LIVE_SOURCE_BOOMBOX,
            BlockPos.ZERO,
            data,
            worldDropped,
            x, y, z,
            volume
        );
        activeTx = tx;
        return tx;
    }

    public static LiveAudioTransmitter beginStationTransmit(BlockPos stationPos, DiscTrackData data, float volume) {
        BlockPos pos = stationPos == null ? BlockPos.ZERO : stationPos;
        return beginStationTransmit(pos, new Vec3(pos.getX() + 0.5, pos.getY() + 0.75, pos.getZ() + 0.5), data, volume);
    }

    public static LiveAudioTransmitter beginStationTransmit(BlockPos stationPos, Vec3 center,
                                                            DiscTrackData data, float volume) {
        stopTransmit();
        BlockPos pos = stationPos == null ? BlockPos.ZERO : stationPos;
        Vec3 c = center == null ? new Vec3(pos.getX() + 0.5, pos.getY() + 0.75, pos.getZ() + 0.5) : center;
        LiveAudioTransmitter tx = new LiveAudioTransmitter(
            NEXT_STREAM_ID.getAndIncrement(),
            DiscNetworking.LIVE_SOURCE_STATION,
            pos,
            data,
            true,
            c.x, c.y, c.z,
            volume
        );
        activeTx = tx;
        return tx;
    }

    public static void updateActiveTransmit(boolean worldDropped, double x, double y, double z,
                                            float volume, boolean paused) {
        LiveAudioTransmitter tx = activeTx;
        if (tx != null) {
            tx.updateState(worldDropped, x, y, z, volume, paused);
        }
    }

    public static void stopTransmit() {
        LiveAudioTransmitter old = activeTx;
        activeTx = null;
        if (old != null) {
            old.stop();
            if (old.hasPending()) {
                DRAINING_TX.add(old);
            }
        }
    }

    public static void handleStart(DiscNetworking.LiveAudioStartS2C payload) {
        stopRemote(payload.relayId());
        RemoteLiveAudioSource src = new RemoteLiveAudioSource(payload.sampleRate());
        RemoteLiveSoundInstance sound = new RemoteLiveSoundInstance(
            src, payload.x(), payload.y(), payload.z(), payload.volume(), payload.paused(),
            DiscNetworking.liveAudioRadius(payload.sourceType()), payload.relayId() < 0
        );
        REMOTE.put(payload.relayId(), sound);
        Minecraft.getInstance().getSoundManager().play(sound);
    }

    public static void handleChunk(DiscNetworking.LiveAudioChunkS2C payload) {
        RemoteLiveSoundInstance sound = REMOTE.get(payload.relayId());
        if (sound != null) {
            sound.source().pushAdpcmChunk(payload.adpcm());
        }
    }

    public static void handleUpdate(DiscNetworking.LiveAudioUpdateS2C payload) {
        RemoteLiveSoundInstance sound = REMOTE.get(payload.relayId());
        if (sound != null) {
            sound.applyUpdate(payload.x(), payload.y(), payload.z(), payload.volume(), payload.paused());
        }
    }

    public static void handleStop(DiscNetworking.LiveAudioStopS2C payload) {
        stopRemote(payload.relayId());
    }

    private static void stopRemote(int relayId) {
        RemoteLiveSoundInstance old = REMOTE.remove(relayId);
        if (old != null) {
            old.markStopped();
            Minecraft.getInstance().getSoundManager().stop(old);
        }
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        boolean connected = mc.getConnection() != null && mc.player != null;

        if (connected) {
            LiveAudioTransmitter draining;
            while ((draining = DRAINING_TX.poll()) != null) {
                draining.flush(ClientPlayNetworking::send);
            }
            LiveAudioTransmitter tx = activeTx;
            if (tx != null) {
                tx.flush(ClientPlayNetworking::send);
            }
        } else {
            DRAINING_TX.clear();
        }

        if (!REMOTE.isEmpty()) {
            long now = System.currentTimeMillis();
            Iterator<Map.Entry<Integer, RemoteLiveSoundInstance>> it = REMOTE.entrySet().iterator();
            while (it.hasNext()) {
                RemoteLiveSoundInstance sound = it.next().getValue();
                if (sound.isStopped() || sound.source().isTimedOut(now, sound.isPaused())) {
                    it.remove();
                    sound.markStopped();
                    mc.getSoundManager().stop(sound);
                }
            }
        }
    }

    public static void stopAll() {
        LiveAudioTransmitter old = activeTx;
        activeTx = null;
        if (old != null) {
            old.stop();
        }
        DRAINING_TX.clear();
        Minecraft mc = Minecraft.getInstance();
        for (RemoteLiveSoundInstance sound : REMOTE.values()) {
            sound.markStopped();
            mc.getSoundManager().stop(sound);
        }
        REMOTE.clear();
    }
}
