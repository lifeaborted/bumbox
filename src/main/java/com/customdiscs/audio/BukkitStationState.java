package com.customdiscs.audio;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.block.RecordPlayerBlockEntity.QueueEntry;
import com.customdiscs.ui.RecordPlayerScreen;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import java.util.ArrayList;
import java.util.List;

public final class BukkitStationState {
    private BukkitStationState() {}

    public static void register() {
        PayloadTypeRegistry.playC2S().register(Queue.TYPE, Queue.CODEC);
        PayloadTypeRegistry.playS2C().register(Pause.TYPE, Pause.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(Pause.TYPE,
            (control, context) -> {
                if (control.action() == 2) RecordPlayerScreen.endStationStream(control.streamId());
                else if (control.action() <= 1) RecordPlayerScreen.applyStationPause(control.streamId(), control.action() == 1);
            });
    }

    public static Queue queue(int streamId, int number, int total, List<QueueEntry> entries) {
        return ClientPlayNetworking.canSend(Queue.TYPE) ? new Queue(streamId, number, total, List.copyOf(entries)) : null;
    }

    public record Queue(int streamId, int number, int total, List<QueueEntry> entries) implements CustomPacketPayload {
        static final Type<Queue> TYPE = new Type<>(CustomDiscsMod.id("bukkit_station_queue"));
        static final StreamCodec<RegistryFriendlyByteBuf, Queue> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeVarInt(value.streamId());
            buf.writeVarInt(value.number());
            buf.writeVarInt(value.total());
            buf.writeByte(value.entries().size());
            for (QueueEntry entry : value.entries()) {
                buf.writeVarInt(entry.number());
                String label = entry.title();
                int points = label.codePointCount(0, label.length());
                buf.writeUtf(label.substring(0, label.offsetByCodePoints(0, Math.min(points, 192))));
            }
        }, buf -> {
            int id = buf.readVarInt();
            int number = buf.readVarInt();
            int total = buf.readVarInt();
            int count = buf.readUnsignedByte();
            if (count > 5) throw new IllegalArgumentException("Invalid station queue size");
            var entries = new ArrayList<QueueEntry>(count);
            for (int i = 0; i < count; i++) entries.add(new QueueEntry(buf.readVarInt(), buf.readUtf(384)));
            return new Queue(id, number, total, List.copyOf(entries));
        });

        @Override public Type<Queue> type() { return TYPE; }
    }

    private record Pause(int streamId, int action) implements CustomPacketPayload {
        static final Type<Pause> TYPE = new Type<>(CustomDiscsMod.id("bukkit_station_pause"));
        static final StreamCodec<RegistryFriendlyByteBuf, Pause> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeVarInt(value.streamId());
            buf.writeByte(value.action());
        }, buf -> new Pause(buf.readVarInt(), buf.readUnsignedByte()));

        @Override public Type<Pause> type() { return TYPE; }
    }
}
