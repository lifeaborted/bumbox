// src/main/java/com/customdiscs/network/DiscNetworking.java
package com.customdiscs.network;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

public final class DiscNetworking {
    public static final int CHUNK_SIZE = 24 * 1024; // 24 КБ — безопасно для Netty
    public static final int CHUNKS_PER_TICK = 2;    // ~960 КБ/с — без лагов сервера

    public static final byte LIVE_SOURCE_BOOMBOX = 0;
    public static final byte LIVE_SOURCE_STATION = 1;
    public static final int BOOMBOX_AUDIO_RADIUS = 16;
    public static final int STATION_AUDIO_RADIUS = 64;
    public static final int LIVE_MAX_CHUNK_BYTES = 4096;

    public static int liveAudioRadius(byte sourceType) {
        return sourceType == LIVE_SOURCE_BOOMBOX ? BOOMBOX_AUDIO_RADIUS : STATION_AUDIO_RADIUS;
    }

    public record UploadChunkC2S(String sha256, int index, int total, byte[] data) implements CustomPacketPayload {
        public static final Type<UploadChunkC2S> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "upload_chunk"));
        public static final StreamCodec<RegistryFriendlyByteBuf, UploadChunkC2S> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, UploadChunkC2S::sha256,
            ByteBufCodecs.VAR_INT, UploadChunkC2S::index,
            ByteBufCodecs.VAR_INT, UploadChunkC2S::total,
            ByteBufCodecs.byteArray(CHUNK_SIZE), UploadChunkC2S::data,
            UploadChunkC2S::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record DownloadChunkS2C(String sha256, int index, int total, byte[] data) implements CustomPacketPayload {
        public static final Type<DownloadChunkS2C> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "download_chunk"));
        public static final StreamCodec<RegistryFriendlyByteBuf, DownloadChunkS2C> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, DownloadChunkS2C::sha256,
            ByteBufCodecs.VAR_INT, DownloadChunkS2C::index,
            ByteBufCodecs.VAR_INT, DownloadChunkS2C::total,
            ByteBufCodecs.byteArray(CHUNK_SIZE), DownloadChunkS2C::data,
            DownloadChunkS2C::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record RequestAudioC2S(String sha256) implements CustomPacketPayload {
        public static final Type<RequestAudioC2S> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "request_audio"));
        public static final StreamCodec<RegistryFriendlyByteBuf, RequestAudioC2S> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, RequestAudioC2S::sha256,
            RequestAudioC2S::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record PlayDiscS2C(BlockPos pos, DiscTrackData data, long startTick) implements CustomPacketPayload {
        public static final Type<PlayDiscS2C> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "play_disc"));
        public static final StreamCodec<RegistryFriendlyByteBuf, PlayDiscS2C> CODEC = StreamCodec.composite(
            BlockPos.STREAM_CODEC, PlayDiscS2C::pos,
            DiscTrackData.STREAM_CODEC, PlayDiscS2C::data,
            ByteBufCodecs.VAR_LONG, PlayDiscS2C::startTick,
            PlayDiscS2C::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record StopDiscS2C(BlockPos pos) implements CustomPacketPayload {
        public static final Type<StopDiscS2C> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "stop_disc"));
        public static final StreamCodec<RegistryFriendlyByteBuf, StopDiscS2C> CODEC = StreamCodec.composite(
            BlockPos.STREAM_CODEC, StopDiscS2C::pos,
            StopDiscS2C::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record FinishRecordC2S(DiscTrackData data, boolean append) implements CustomPacketPayload {
        public static final Type<FinishRecordC2S> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "finish_record"));
        public static final StreamCodec<RegistryFriendlyByteBuf, FinishRecordC2S> CODEC = StreamCodec.composite(
            DiscTrackData.STREAM_CODEC, FinishRecordC2S::data,
            ByteBufCodecs.BOOL, FinishRecordC2S::append,
            FinishRecordC2S::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record ClearDiscC2S() implements CustomPacketPayload {
        public static final Type<ClearDiscC2S> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "clear_disc"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ClearDiscC2S> CODEC =
            StreamCodec.unit(new ClearDiscC2S());
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record PrintCoverC2S() implements CustomPacketPayload {
        public static final Type<PrintCoverC2S> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "print_cover"));
        public static final StreamCodec<RegistryFriendlyByteBuf, PrintCoverC2S> CODEC =
            StreamCodec.unit(new PrintCoverC2S());
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record ExtractAlbumDiscC2S(int syncId, int slotIndex) implements CustomPacketPayload {
        public static final Type<ExtractAlbumDiscC2S> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "extract_album_disc"));
        public static final StreamCodec<RegistryFriendlyByteBuf, ExtractAlbumDiscC2S> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, ExtractAlbumDiscC2S::syncId,
            ByteBufCodecs.VAR_INT, ExtractAlbumDiscC2S::slotIndex,
            ExtractAlbumDiscC2S::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record RecordPlayerControlC2S(BlockPos pos, byte action) implements CustomPacketPayload {
        public static final byte ACTION_TOGGLE_PAUSE = 0;
        public static final byte ACTION_PREV = 1;
        public static final byte ACTION_NEXT = 2;
        public static final byte ACTION_STOP = 3;
        public static final byte ACTION_TOGGLE_SHUFFLE = 4;
        public static final byte ACTION_TOGGLE_REPEAT = 5;

        public static final Type<RecordPlayerControlC2S> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "record_player_control"));
        public static final StreamCodec<RegistryFriendlyByteBuf, RecordPlayerControlC2S> CODEC = StreamCodec.composite(
            BlockPos.STREAM_CODEC, RecordPlayerControlC2S::pos,
            ByteBufCodecs.BYTE, RecordPlayerControlC2S::action,
            RecordPlayerControlC2S::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    // === Живая ретрансляция звука (станция 2×2 с антенной + переносной бумбокс) ===

    public record LiveAudioStartC2S(
        int streamId, byte sourceType, BlockPos stationPos,
        boolean worldDropped, double x, double y, double z,
        int sampleRate, float volume, DiscTrackData data
    ) implements CustomPacketPayload {
        public static final Type<LiveAudioStartC2S> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "live_audio_start_c2s"));
        public static final StreamCodec<RegistryFriendlyByteBuf, LiveAudioStartC2S> CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeVarInt(p.streamId);
                buf.writeByte(p.sourceType);
                buf.writeBlockPos(p.stationPos);
                buf.writeBoolean(p.worldDropped);
                buf.writeDouble(p.x);
                buf.writeDouble(p.y);
                buf.writeDouble(p.z);
                buf.writeVarInt(p.sampleRate);
                buf.writeFloat(p.volume);
                DiscTrackData.STREAM_CODEC.encode(buf, p.data);
            },
            buf -> new LiveAudioStartC2S(
                buf.readVarInt(),
                buf.readByte(),
                buf.readBlockPos(),
                buf.readBoolean(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readVarInt(),
                buf.readFloat(),
                DiscTrackData.STREAM_CODEC.decode(buf)
            )
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record LiveAudioChunkC2S(int streamId, int seq, byte[] adpcm) implements CustomPacketPayload {
        public static final Type<LiveAudioChunkC2S> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "live_audio_chunk_c2s"));
        public static final StreamCodec<RegistryFriendlyByteBuf, LiveAudioChunkC2S> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, LiveAudioChunkC2S::streamId,
            ByteBufCodecs.VAR_INT, LiveAudioChunkC2S::seq,
            ByteBufCodecs.byteArray(LIVE_MAX_CHUNK_BYTES), LiveAudioChunkC2S::adpcm,
            LiveAudioChunkC2S::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record LiveAudioUpdateC2S(
        int streamId, boolean worldDropped, double x, double y, double z, float volume, boolean paused
    ) implements CustomPacketPayload {
        public static final Type<LiveAudioUpdateC2S> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "live_audio_update_c2s"));
        public static final StreamCodec<RegistryFriendlyByteBuf, LiveAudioUpdateC2S> CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeVarInt(p.streamId);
                buf.writeBoolean(p.worldDropped);
                buf.writeDouble(p.x);
                buf.writeDouble(p.y);
                buf.writeDouble(p.z);
                buf.writeFloat(p.volume);
                buf.writeBoolean(p.paused);
            },
            buf -> new LiveAudioUpdateC2S(
                buf.readVarInt(),
                buf.readBoolean(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readFloat(),
                buf.readBoolean()
            )
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record LiveAudioStopC2S(int streamId) implements CustomPacketPayload {
        public static final Type<LiveAudioStopC2S> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "live_audio_stop_c2s"));
        public static final StreamCodec<RegistryFriendlyByteBuf, LiveAudioStopC2S> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, LiveAudioStopC2S::streamId,
            LiveAudioStopC2S::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record LiveAudioStartS2C(
        int relayId, byte sourceType, double x, double y, double z,
        int sampleRate, float volume, boolean paused, DiscTrackData data
    ) implements CustomPacketPayload {
        public static final Type<LiveAudioStartS2C> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "live_audio_start_s2c"));
        public static final StreamCodec<RegistryFriendlyByteBuf, LiveAudioStartS2C> CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeVarInt(p.relayId);
                buf.writeByte(p.sourceType);
                buf.writeDouble(p.x);
                buf.writeDouble(p.y);
                buf.writeDouble(p.z);
                buf.writeVarInt(p.sampleRate);
                buf.writeFloat(p.volume);
                buf.writeBoolean(p.paused);
                DiscTrackData.STREAM_CODEC.encode(buf, p.data);
            },
            buf -> new LiveAudioStartS2C(
                buf.readVarInt(),
                buf.readByte(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readDouble(),
                buf.readVarInt(),
                buf.readFloat(),
                buf.readBoolean(),
                DiscTrackData.STREAM_CODEC.decode(buf)
            )
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record LiveAudioChunkS2C(int relayId, int seq, byte[] adpcm) implements CustomPacketPayload {
        public static final Type<LiveAudioChunkS2C> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "live_audio_chunk_s2c"));
        public static final StreamCodec<RegistryFriendlyByteBuf, LiveAudioChunkS2C> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, LiveAudioChunkS2C::relayId,
            ByteBufCodecs.VAR_INT, LiveAudioChunkS2C::seq,
            ByteBufCodecs.byteArray(LIVE_MAX_CHUNK_BYTES), LiveAudioChunkS2C::adpcm,
            LiveAudioChunkS2C::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record LiveAudioUpdateS2C(
        int relayId, double x, double y, double z, float volume, boolean paused
    ) implements CustomPacketPayload {
        public static final Type<LiveAudioUpdateS2C> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "live_audio_update_s2c"));
        public static final StreamCodec<RegistryFriendlyByteBuf, LiveAudioUpdateS2C> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, LiveAudioUpdateS2C::relayId,
            ByteBufCodecs.DOUBLE, LiveAudioUpdateS2C::x,
            ByteBufCodecs.DOUBLE, LiveAudioUpdateS2C::y,
            ByteBufCodecs.DOUBLE, LiveAudioUpdateS2C::z,
            ByteBufCodecs.FLOAT, LiveAudioUpdateS2C::volume,
            ByteBufCodecs.BOOL, LiveAudioUpdateS2C::paused,
            LiveAudioUpdateS2C::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record LiveAudioStopS2C(int relayId) implements CustomPacketPayload {
        public static final Type<LiveAudioStopS2C> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(CustomDiscsMod.MOD_ID, "live_audio_stop_s2c"));
        public static final StreamCodec<RegistryFriendlyByteBuf, LiveAudioStopS2C> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, LiveAudioStopS2C::relayId,
            LiveAudioStopS2C::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record BoomboxToggleS2C(String boomboxId) implements CustomPacketPayload {
        public static final Type<BoomboxToggleS2C> TYPE = new Type<>(CustomDiscsMod.id("boombox_toggle"));
        public static final StreamCodec<RegistryFriendlyByteBuf, BoomboxToggleS2C> CODEC = StreamCodec.composite(
            ByteBufCodecs.stringUtf8(64), BoomboxToggleS2C::boomboxId,
            BoomboxToggleS2C::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record StationToggleS2C(BlockPos pos) implements CustomPacketPayload {
        public static final Type<StationToggleS2C> TYPE = new Type<>(CustomDiscsMod.id("station_toggle"));
        public static final StreamCodec<RegistryFriendlyByteBuf, StationToggleS2C> CODEC = StreamCodec.composite(
            BlockPos.STREAM_CODEC, StationToggleS2C::pos, StationToggleS2C::new
        );
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    private record QueuedSend(ServerPlayer player, DownloadChunkS2C payload) {}
    private static final Queue<QueuedSend> SEND_QUEUE = new ConcurrentLinkedQueue<>();

    public static void clearQueue() {
        SEND_QUEUE.clear();
    }

    public static void tickServerQueue(MinecraftServer server) {
        int sent = 0;
        while (sent < CHUNKS_PER_TICK) {
            QueuedSend task = SEND_QUEUE.poll();
            if (task == null) break;
            if (!task.player.hasDisconnected()) {
                ServerPlayNetworking.send(task.player, task.payload);
                sent++;
            }
        }
    }

    public static void prePushToOtherPlayers(MinecraftServer server, ServerPlayer uploader, String sha256) {
        byte[] bytes = DiscCacheManager.serverCache().readAllBytes(sha256);
        if (bytes == null) return;
        for (ServerPlayer other : server.getPlayerList().getPlayers()) {
            if (!other.getUUID().equals(uploader.getUUID())) {
                enqueueFile(other, sha256, bytes);
            }
        }
    }

    public static void enqueueFile(ServerPlayer target, String sha256, byte[] fullFile) {
        int total = (fullFile.length + CHUNK_SIZE - 1) / CHUNK_SIZE;
        for (int idx = 0; idx < total; idx++) {
            int start = idx * CHUNK_SIZE;
            int len = Math.min(CHUNK_SIZE, fullFile.length - start);
            byte[] slice = new byte[len];
            System.arraycopy(fullFile, start, slice, 0, len);
            SEND_QUEUE.add(new QueuedSend(target, new DownloadChunkS2C(sha256, idx, total, slice)));
        }
    }

    public static void sendPlayToPlayer(ServerPlayer p, BlockPos pos, DiscTrackData data, long tick) {
        ServerPlayNetworking.send(p, new PlayDiscS2C(pos, data, tick));
    }

    public static void sendStopToPlayer(ServerPlayer p, BlockPos pos) {
        ServerPlayNetworking.send(p, new StopDiscS2C(pos));
    }

    public static void registerPayloads() {
        PayloadTypeRegistry.playC2S().register(UploadChunkC2S.TYPE, UploadChunkC2S.CODEC);
        PayloadTypeRegistry.playC2S().register(RequestAudioC2S.TYPE, RequestAudioC2S.CODEC);
        PayloadTypeRegistry.playC2S().register(FinishRecordC2S.TYPE, FinishRecordC2S.CODEC);
        PayloadTypeRegistry.playC2S().register(ClearDiscC2S.TYPE, ClearDiscC2S.CODEC);
        PayloadTypeRegistry.playC2S().register(PrintCoverC2S.TYPE, PrintCoverC2S.CODEC);
        PayloadTypeRegistry.playC2S().register(ExtractAlbumDiscC2S.TYPE, ExtractAlbumDiscC2S.CODEC);
        PayloadTypeRegistry.playC2S().register(RecordPlayerControlC2S.TYPE, RecordPlayerControlC2S.CODEC);
        PayloadTypeRegistry.playC2S().register(LiveAudioStartC2S.TYPE, LiveAudioStartC2S.CODEC);
        PayloadTypeRegistry.playC2S().register(LiveAudioChunkC2S.TYPE, LiveAudioChunkC2S.CODEC);
        PayloadTypeRegistry.playC2S().register(LiveAudioUpdateC2S.TYPE, LiveAudioUpdateC2S.CODEC);
        PayloadTypeRegistry.playC2S().register(LiveAudioStopC2S.TYPE, LiveAudioStopC2S.CODEC);
        PayloadTypeRegistry.playS2C().register(DownloadChunkS2C.TYPE, DownloadChunkS2C.CODEC);
        PayloadTypeRegistry.playS2C().register(PlayDiscS2C.TYPE, PlayDiscS2C.CODEC);
        PayloadTypeRegistry.playS2C().register(StopDiscS2C.TYPE, StopDiscS2C.CODEC);
        PayloadTypeRegistry.playS2C().register(BoomboxToggleS2C.TYPE, BoomboxToggleS2C.CODEC);
        PayloadTypeRegistry.playS2C().register(StationToggleS2C.TYPE, StationToggleS2C.CODEC);
        PayloadTypeRegistry.playS2C().register(LiveAudioStartS2C.TYPE, LiveAudioStartS2C.CODEC);
        PayloadTypeRegistry.playS2C().register(LiveAudioChunkS2C.TYPE, LiveAudioChunkS2C.CODEC);
        PayloadTypeRegistry.playS2C().register(LiveAudioUpdateS2C.TYPE, LiveAudioUpdateS2C.CODEC);
        PayloadTypeRegistry.playS2C().register(LiveAudioStopS2C.TYPE, LiveAudioStopS2C.CODEC);
    }
}
