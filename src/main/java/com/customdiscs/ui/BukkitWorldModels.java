package com.customdiscs.ui;

import com.customdiscs.CustomDiscsMod;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public final class BukkitWorldModels {
    private static ClientPacketListener subscribed;
    private static int version;

    private BukkitWorldModels() {}

    public static void register() {
        PayloadTypeRegistry.playC2S().register(Subscribe.TYPE, Subscribe.CODEC);
    }

    public static void updateConnection(ClientPacketListener connection) {
        if (connection == null) {
            subscribed = null;
            version = 0;
            return;
        }
        int supported = BukkitDeviceUi.supported() ? 2 : 1;
        if ((connection != subscribed || supported > version) && ClientPlayNetworking.canSend(Subscribe.TYPE)) {
            ClientPlayNetworking.send(new Subscribe(supported));
            subscribed = connection;
            version = supported;
        }
    }

    private record Subscribe(int version) implements CustomPacketPayload {
        static final Type<Subscribe> TYPE = new Type<>(CustomDiscsMod.id("bukkit_display_v2"));
        static final StreamCodec<RegistryFriendlyByteBuf, Subscribe> CODEC = StreamCodec.of(
            (buffer, subscribe) -> buffer.writeByte(subscribe.version), buffer -> new Subscribe(buffer.readUnsignedByte()));

        @Override
        public Type<Subscribe> type() {
            return TYPE;
        }
    }
}
