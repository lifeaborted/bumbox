package com.customdiscs.audio;

import com.customdiscs.CustomDiscsMod;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

public final class BukkitBoomboxSource {
    private BukkitBoomboxSource() {}

    public static void register() {
        PayloadTypeRegistry.playC2S().register(Bind.TYPE, Bind.CODEC);
        PayloadTypeRegistry.playS2C().register(Source.TYPE, Source.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(Source.TYPE,
            (source, context) -> ClientBoomboxController.applyBukkitSource(source.streamId(), source.mode(), source.position()));
    }

    static Bind bind(int streamId, String id) {
        if (id == null || !ClientPlayNetworking.canSend(Bind.TYPE)) return null;
        try {
            return new Bind(streamId, UUID.fromString(id));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    record Bind(int streamId, UUID id) implements CustomPacketPayload {
        static final Type<Bind> TYPE = new Type<>(CustomDiscsMod.id("bukkit_boombox_bind"));
        static final StreamCodec<RegistryFriendlyByteBuf, Bind> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeVarInt(value.streamId());
            buf.writeUUID(value.id());
        }, buf -> new Bind(buf.readVarInt(), buf.readUUID()));

        @Override public Type<Bind> type() { return TYPE; }
    }

    private record Source(int streamId, int mode, Vec3 position) implements CustomPacketPayload {
        static final Type<Source> TYPE = new Type<>(CustomDiscsMod.id("bukkit_boombox_source"));
        static final StreamCodec<RegistryFriendlyByteBuf, Source> CODEC = StreamCodec.of((buf, value) -> {
            buf.writeVarInt(value.streamId());
            buf.writeByte(value.mode());
            if (value.mode() == 2) {
                buf.writeDouble(value.position().x);
                buf.writeDouble(value.position().y);
                buf.writeDouble(value.position().z);
            }
        }, buf -> {
            int id = buf.readVarInt();
            int mode = buf.readUnsignedByte();
            if (mode > 2) throw new IllegalArgumentException("Invalid boombox source mode");
            return new Source(id, mode, mode == 2 ? new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble()) : null);
        });

        @Override public Type<Source> type() { return TYPE; }
    }
}
