package com.customdiscs.network;

import com.customdiscs.audio.ImaAdpcmCodec;
import com.customdiscs.block.RecordPlayerBlock;
import com.customdiscs.block.RecordPlayerBlockEntity;
import com.customdiscs.data.DiscTrackData;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Серверная ретрансляция живых IMA-ADPCM потоков (без записи на диск):
 * - Источник (владелец бумбокса или запустивший онлайн-эфир на станции 2×2 с антенной)
 *   передаёт сжатые чанки IMA-ADPCM (~2 КБ / ~93 мс);
 * - Сервер хранит только короткий кольцевой буфер (2 последних чанка) в RAM и
 *   пересылает их ближайшим игрокам в радиусе источника;
 * - Владелец потока исключается из получателей (нет эха).
 */
public final class LiveAudioServerRelay {
    private static final double MAX_DROP_DIST_SQ = 96.0 * 96.0;
    private static final int RING_BUFFER_SIZE = 2;
    private static final long IDLE_TIMEOUT_TICKS = 200L;
    private static final int MAX_BUCKET_TOKENS = 16;
    private static final int REFILL_PER_TICK = 2;

    private record BufferedChunk(int seq, byte[] adpcm) {}

    private static final class ActiveStream {
        final UUID ownerUuid;
        final int clientStreamId;
        final int relayId;
        final byte sourceType;
        final ResourceKey<Level> dimension;
        final BlockPos stationPos;
        final DiscTrackData data;
        final int sampleRate;
        final int radius;

        boolean worldDropped;
        double x, y, z;
        double lastBroadcastX, lastBroadcastY, lastBroadcastZ;
        float volume;
        boolean paused;

        long lastChunkTick;
        int bucketTokens = MAX_BUCKET_TOKENS;
        final Set<UUID> listeners = new HashSet<>();
        final Deque<BufferedChunk> ring = new ArrayDeque<>(RING_BUFFER_SIZE);

        ActiveStream(UUID ownerUuid, int clientStreamId, int relayId, byte sourceType,
                     ResourceKey<Level> dimension, BlockPos stationPos, DiscTrackData data,
                     int sampleRate, boolean worldDropped, double x, double y, double z,
                     float volume, long nowTick) {
            this.ownerUuid = ownerUuid;
            this.clientStreamId = clientStreamId;
            this.relayId = relayId;
            this.sourceType = sourceType;
            this.dimension = dimension;
            this.stationPos = stationPos;
            this.data = data;
            this.sampleRate = sampleRate;
            this.radius = DiscNetworking.liveAudioRadius(sourceType);
            this.worldDropped = worldDropped;
            this.x = x;
            this.y = y;
            this.z = z;
            this.lastBroadcastX = x;
            this.lastBroadcastY = y;
            this.lastBroadcastZ = z;
            this.volume = volume;
            this.lastChunkTick = nowTick;
        }

        double distSqTo(ServerPlayer player) {
            double dx = player.getX() - x;
            double dy = (player.getY() + 1.0) - y;
            double dz = player.getZ() - z;
            return dx * dx + dy * dy + dz * dz;
        }

        DiscNetworking.LiveAudioStartS2C startPacket() {
            return new DiscNetworking.LiveAudioStartS2C(
                relayId, sourceType, x, y, z, sampleRate, volume, paused, data
            );
        }

        DiscNetworking.LiveAudioUpdateS2C updatePacket() {
            return new DiscNetworking.LiveAudioUpdateS2C(relayId, x, y, z, volume, paused);
        }
    }

    private static final Map<UUID, ActiveStream> BY_OWNER = new ConcurrentHashMap<>();
    private static final AtomicInteger NEXT_RELAY_ID = new AtomicInteger(1);
    private static long serverTick;

    private LiveAudioServerRelay() {}

    public static void handleStart(ServerPlayer owner, DiscNetworking.LiveAudioStartC2S payload) {
        if (owner == null || payload == null) return;
        MinecraftServer server = owner.getServer();
        if (server == null) return;
        ServerLevel level = owner.serverLevel();

        stopOwnerStream(server, owner.getUUID());

        int sampleRate = Math.clamp(payload.sampleRate(), 8000, 96000);
        float volume = Math.max(0.0f, Math.min(1.0f, payload.volume()));
        double sx, sy, sz;
        boolean dropped = false;
        BlockPos stationPos = payload.stationPos();

        if (payload.sourceType() == DiscNetworking.LIVE_SOURCE_STATION) {
            if (stationPos == null || !owner.blockPosition().closerThan(stationPos, DiscNetworking.STATION_AUDIO_RADIUS)) {
                return;
            }
            if (!(level.getBlockEntity(stationPos) instanceof RecordPlayerBlockEntity be) || !be.hasAntenna()) {
                return;
            }
            stopStationAt(level, stationPos);
            Vec3 center = RecordPlayerBlock.stationCenter(level, stationPos);
            sx = center.x;
            sy = center.y;
            sz = center.z;
        } else {
            if (payload.worldDropped() && isFinite(payload.x(), payload.y(), payload.z())
                && distSq(owner.getX(), owner.getY() + 1.0, owner.getZ(), payload.x(), payload.y(), payload.z()) <= MAX_DROP_DIST_SQ) {
                dropped = true;
                sx = payload.x();
                sy = payload.y();
                sz = payload.z();
            } else {
                sx = owner.getX();
                sy = owner.getY() + 1.0;
                sz = owner.getZ();
            }
        }

        int relayId = NEXT_RELAY_ID.getAndIncrement();
        ActiveStream stream = new ActiveStream(
            owner.getUUID(), payload.streamId(), relayId, payload.sourceType(),
            level.dimension(), stationPos, payload.data(),
            sampleRate, dropped, sx, sy, sz, volume, serverTick
        );
        BY_OWNER.put(owner.getUUID(), stream);

        DiscNetworking.LiveAudioStartS2C startPkt = stream.startPacket();
        for (ServerPlayer p : level.players()) {
            if (p.getUUID().equals(owner.getUUID())) continue;
            if (stream.distSqTo(p) <= stream.radius * stream.radius) {
                stream.listeners.add(p.getUUID());
                ServerPlayNetworking.send(p, startPkt);
            }
        }
    }

    public static void handleChunk(ServerPlayer owner, DiscNetworking.LiveAudioChunkC2S payload) {
        if (owner == null || payload == null) return;
        ActiveStream stream = BY_OWNER.get(owner.getUUID());
        if (stream == null || stream.clientStreamId != payload.streamId()) return;

        byte[] adpcm = payload.adpcm();
        if (adpcm == null || adpcm.length == 0 || adpcm.length > DiscNetworking.LIVE_MAX_CHUNK_BYTES) return;
        if ((adpcm.length % ImaAdpcmCodec.BLOCK_BYTES) != 0) return;

        if (stream.bucketTokens <= 0) return;
        stream.bucketTokens--;
        stream.lastChunkTick = serverTick;

        byte[] copy = adpcm.clone();
        while (stream.ring.size() >= RING_BUFFER_SIZE) {
            stream.ring.pollFirst();
        }
        stream.ring.addLast(new BufferedChunk(payload.seq(), copy));

        MinecraftServer server = owner.getServer();
        if (server == null) return;
        ServerLevel level = server.getLevel(stream.dimension);
        if (level == null) return;

        DiscNetworking.LiveAudioChunkS2C pkt = new DiscNetworking.LiveAudioChunkS2C(
            stream.relayId, payload.seq(), copy
        );
        for (ServerPlayer p : level.players()) {
            if (stream.listeners.contains(p.getUUID())) {
                ServerPlayNetworking.send(p, pkt);
            }
        }
    }

    public static void handleUpdate(ServerPlayer owner, DiscNetworking.LiveAudioUpdateC2S payload) {
        if (owner == null || payload == null) return;
        ActiveStream stream = BY_OWNER.get(owner.getUUID());
        if (stream == null || stream.clientStreamId != payload.streamId()) return;

        stream.volume = Math.max(0.0f, Math.min(1.0f, payload.volume()));
        stream.paused = payload.paused();
        if (!stream.paused) {
            stream.lastChunkTick = serverTick;
        }
        if (stream.sourceType == DiscNetworking.LIVE_SOURCE_BOOMBOX) {
            if (payload.worldDropped() && isFinite(payload.x(), payload.y(), payload.z())
                && distSq(owner.getX(), owner.getY() + 1.0, owner.getZ(), payload.x(), payload.y(), payload.z()) <= MAX_DROP_DIST_SQ) {
                stream.worldDropped = true;
                stream.x = payload.x();
                stream.y = payload.y();
                stream.z = payload.z();
            } else {
                stream.worldDropped = false;
                stream.x = owner.getX();
                stream.y = owner.getY() + 1.0;
                stream.z = owner.getZ();
            }
        }
        broadcastUpdate(owner.getServer(), stream);
    }

    public static void handleStop(ServerPlayer owner, int streamId) {
        if (owner == null) return;
        ActiveStream stream = BY_OWNER.get(owner.getUUID());
        if (stream == null || stream.clientStreamId != streamId) return;
        if (BY_OWNER.remove(owner.getUUID(), stream)) {
            broadcastStop(owner.getServer(), stream);
        }
    }

    public static void stopOwnerStream(MinecraftServer server, UUID ownerUuid) {
        if (ownerUuid == null) return;
        ActiveStream stream = BY_OWNER.remove(ownerUuid);
        if (stream != null && server != null) {
            broadcastStop(server, stream);
        }
    }

    public static boolean toggleStationAt(ServerLevel level, BlockPos pos) {
        for (ActiveStream stream : BY_OWNER.values()) {
            if (stream.sourceType != DiscNetworking.LIVE_SOURCE_STATION
                || !stream.dimension.equals(level.dimension()) || !pos.equals(stream.stationPos)) continue;
            ServerPlayer owner = level.getServer().getPlayerList().getPlayer(stream.ownerUuid);
            if (owner != null && !owner.hasDisconnected() && owner.serverLevel() == level
                && ServerPlayNetworking.canSend(owner, DiscNetworking.StationToggleS2C.TYPE)) {
                ServerPlayNetworking.send(owner, new DiscNetworking.StationToggleS2C(pos));
                return true;
            }
        }
        return false;
    }

    public static void stopStationAt(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null) return;
        ResourceKey<Level> dim = level.dimension();
        List<ActiveStream> toStop = new ArrayList<>();
        for (ActiveStream s : BY_OWNER.values()) {
            if (s.sourceType == DiscNetworking.LIVE_SOURCE_STATION
                && s.dimension.equals(dim) && pos.equals(s.stationPos)) {
                toStop.add(s);
            }
        }
        for (ActiveStream s : toStop) {
            if (BY_OWNER.remove(s.ownerUuid, s)) {
                broadcastStop(level.getServer(), s);
            }
        }
    }

    public static void handlePlayerDisconnect(ServerPlayer player) {
        if (player == null) return;
        UUID id = player.getUUID();
        stopOwnerStream(player.getServer(), id);
        for (ActiveStream s : BY_OWNER.values()) {
            s.listeners.remove(id);
        }
    }

    public static void tick(MinecraftServer server) {
        serverTick++;
        if (BY_OWNER.isEmpty()) return;

        Iterator<Map.Entry<UUID, ActiveStream>> it = BY_OWNER.entrySet().iterator();
        while (it.hasNext()) {
            ActiveStream stream = it.next().getValue();
            stream.bucketTokens = Math.min(MAX_BUCKET_TOKENS, stream.bucketTokens + REFILL_PER_TICK);

            ServerPlayer owner = server.getPlayerList().getPlayer(stream.ownerUuid);
            ServerLevel level = server.getLevel(stream.dimension);
            if (owner == null || owner.hasDisconnected() || level == null
                || !owner.serverLevel().dimension().equals(stream.dimension)) {
                it.remove();
                broadcastStop(server, stream);
                continue;
            }

            if (!stream.paused && (serverTick - stream.lastChunkTick) > IDLE_TIMEOUT_TICKS) {
                it.remove();
                broadcastStop(server, stream);
                continue;
            }

            if (stream.sourceType == DiscNetworking.LIVE_SOURCE_STATION && (serverTick % 20L == 0L)) {
                if (!(level.getBlockEntity(stream.stationPos) instanceof RecordPlayerBlockEntity be) || !be.hasAntenna()) {
                    it.remove();
                    broadcastStop(server, stream);
                    continue;
                }
            }

            if (stream.sourceType == DiscNetworking.LIVE_SOURCE_BOOMBOX && !stream.worldDropped && (serverTick % 4L == 0L)) {
                stream.x = owner.getX();
                stream.y = owner.getY() + 1.0;
                stream.z = owner.getZ();
                if (distSq(stream.x, stream.y, stream.z,
                        stream.lastBroadcastX, stream.lastBroadcastY, stream.lastBroadcastZ) > 0.0625) {
                    broadcastUpdate(server, stream);
                }
            }

            if (serverTick % 10L == 0L) {
                int stopRadius = stream.radius + 4; // Hysteresis. OpenAL is already silent beyond radius.
                Set<UUID> seenInLevel = new HashSet<>();
                for (ServerPlayer p : level.players()) {
                    if (p.getUUID().equals(stream.ownerUuid)) continue;
                    seenInLevel.add(p.getUUID());
                    double dSq = stream.distSqTo(p);
                    if (dSq <= stream.radius * stream.radius && stream.listeners.add(p.getUUID())) {
                        ServerPlayNetworking.send(p, stream.startPacket());
                        for (BufferedChunk bc : stream.ring) {
                            ServerPlayNetworking.send(p, new DiscNetworking.LiveAudioChunkS2C(
                                stream.relayId, bc.seq(), bc.adpcm()
                            ));
                        }
                    } else if (dSq > stopRadius * stopRadius && stream.listeners.remove(p.getUUID())) {
                        ServerPlayNetworking.send(p, new DiscNetworking.LiveAudioStopS2C(stream.relayId));
                    }
                }
                stream.listeners.removeIf(uuid -> !seenInLevel.contains(uuid));
            }
        }
    }

    public static void clearAll() {
        BY_OWNER.clear();
        serverTick = 0L;
    }

    private static void broadcastUpdate(MinecraftServer server, ActiveStream stream) {
        if (server == null) return;
        stream.lastBroadcastX = stream.x;
        stream.lastBroadcastY = stream.y;
        stream.lastBroadcastZ = stream.z;
        ServerLevel level = server.getLevel(stream.dimension);
        if (level == null) return;
        DiscNetworking.LiveAudioUpdateS2C pkt = stream.updatePacket();
        for (ServerPlayer p : level.players()) {
            if (stream.listeners.contains(p.getUUID())) {
                ServerPlayNetworking.send(p, pkt);
            }
        }
    }

    private static void broadcastStop(MinecraftServer server, ActiveStream stream) {
        if (server == null) return;
        DiscNetworking.LiveAudioStopS2C stopPkt = new DiscNetworking.LiveAudioStopS2C(stream.relayId);
        for (UUID uuid : stream.listeners) {
            ServerPlayer p = server.getPlayerList().getPlayer(uuid);
            if (p != null && !p.hasDisconnected()) {
                ServerPlayNetworking.send(p, stopPkt);
            }
        }
        stream.listeners.clear();
        stream.ring.clear();
    }

    private static boolean isFinite(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
    }

    private static double distSq(double ax, double ay, double az, double bx, double by, double bz) {
        double dx = ax - bx;
        double dy = ay - by;
        double dz = az - bz;
        return dx * dx + dy * dy + dz * dz;
    }
}
