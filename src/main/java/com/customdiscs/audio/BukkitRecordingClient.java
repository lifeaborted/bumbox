package com.customdiscs.audio;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscTrackData;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public final class BukkitRecordingClient {
    private static final int CHUNK_BYTES = 16384;
    private static int generation;
    private static boolean preparing;
    private static byte[] upload;
    private static int offset;

    private BukkitRecordingClient() {}

    public static void register() {
        PayloadTypeRegistry.playC2S().register(RecordingPacket.TYPE, RecordingPacket.CODEC);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
            literal("customdiscsrecord").then(argument("file", StringArgumentType.greedyString()).executes(
                ctx -> prepare(StringArgumentType.getString(ctx, "file"))))
        ));
    }

    public static int prepare(String file) {
        return prepare(file, null);
    }

    public static int prepare(String file, java.util.function.Consumer<String> status) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || !ClientPlayNetworking.canSend(RecordingPacket.TYPE)) {
            feedback("Сервер не поддерживает запись Custom Discs.");
            return 0;
        }
        if (preparing || upload != null) {
            feedback("Запись уже готовится или отправляется.");
            return 0;
        }
        preparing = true;
        int request = ++generation;
        var connection = client.getConnection();
        Thread.ofVirtual().start(() -> {
            try {
                Path path = Path.of(file.strip());
                byte[] title = fileTitle(path);
                byte[] audio;
                try (var input = Files.newInputStream(path)) {
                    short[] pcm = PureJavaAudioDecoder.decodeToMono32kPcm(input, DiscTrackData.MAX_DURATION_SEC);
                    audio = ImaAdpcmCodec.encode(pcm, ImaAdpcmCodec.SAMPLE_RATE);
                }
                client.execute(() -> {
                    if (generation != request) return;
                    preparing = false;
                    if (client.getConnection() != connection || !ClientPlayNetworking.canSend(RecordingPacket.TYPE)) return;
                    upload = audio;
                    offset = 0;
                    if (status != null) status.accept("Отправка записи на сервер…");
                    boolean extended = status != null;
                    var header = ByteBuffer.allocate(5 + (extended ? title.length : 0)).put((byte) 0).putInt(audio.length);
                    if (extended) header.put(title);
                    ClientPlayNetworking.send(new RecordingPacket(header.array()));
                });
            } catch (Exception ex) {
                client.execute(() -> {
                    if (generation != request) return;
                    preparing = false;
                    String error = "Не удалось открыть MP3, AAC или M4A.";
                    if (status != null) status.accept(error);
                    else feedback(error);
                });
            }
        });
        return 1;
    }

    private static byte[] fileTitle(Path path) {
        String name = path.getFileName().toString();
        int extension = name.lastIndexOf('.');
        if (extension > 0) name = name.substring(0, extension);
        int length = name.codePointCount(0, name.length());
        return name.substring(0, name.offsetByCodePoints(0, Math.min(60, length)))
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    public static boolean busy() {
        return preparing || upload != null;
    }

    public static void tick() {
        if (upload == null) return;
        if (!ClientPlayNetworking.canSend(RecordingPacket.TYPE)) {
            reset();
            return;
        }
        for (int i = 0; i < 4 && offset < upload.length; i++) {
            int count = Math.min(CHUNK_BYTES, upload.length - offset);
            byte[] chunk = new byte[count + 1];
            chunk[0] = 1;
            System.arraycopy(upload, offset, chunk, 1, count);
            ClientPlayNetworking.send(new RecordingPacket(chunk));
            offset += count;
        }
        if (offset == upload.length) {
            ClientPlayNetworking.send(new RecordingPacket(new byte[]{2}));
            upload = null;
        }
    }

    public static void reset() {
        generation++;
        upload = null;
        preparing = false;
    }

    private static void feedback(String message) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(Component.literal(message), false);
    }

    private record RecordingPacket(byte[] bytes) implements CustomPacketPayload {
        static final Type<RecordingPacket> TYPE = new Type<>(CustomDiscsMod.id("bukkit_record_v1"));
        static final StreamCodec<RegistryFriendlyByteBuf, RecordingPacket> CODEC = StreamCodec.of(
            (buffer, packet) -> buffer.writeBytes(packet.bytes), buffer -> {
                byte[] bytes = new byte[buffer.readableBytes()];
                buffer.readBytes(bytes);
                return new RecordingPacket(bytes);
            });

        @Override
        public Type<RecordingPacket> type() {
            return TYPE;
        }
    }
}
