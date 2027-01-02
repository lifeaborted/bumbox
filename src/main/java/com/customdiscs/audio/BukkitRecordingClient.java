package com.customdiscs.audio;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.data.TokenStore;
import com.customdiscs.services.TrackProviders;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public final class BukkitRecordingClient {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private static final int CHUNK_BYTES = 16384;
    private static int generation;
    private static volatile boolean preparing;
    private static volatile byte[] upload;
    private static volatile int offset;
    private static volatile float progress;
    private static Runnable onUploadFinished;

    private BukkitRecordingClient() {}

    public static void register() {
        PayloadTypeRegistry.playC2S().register(RecordingPacket.TYPE, RecordingPacket.CODEC);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
            literal("customdiscsrecord").then(argument("file", StringArgumentType.greedyString()).executes(
                ctx -> prepare(StringArgumentType.getString(ctx, "file"))))
        ));
    }

    public static boolean isUrl(String raw) {
        if (raw == null) return false;
        String s = raw.strip().toLowerCase(java.util.Locale.ROOT);
        return s.startsWith("http://") || s.startsWith("https://");
    }

    public static float progress() {
        if (upload != null && upload.length > 0) {
            return Math.max(0.0f, Math.min(1.0f, (float) offset / upload.length));
        }
        return progress;
    }

    public static int prepare(String file) {
        return prepare(file, null);
    }

    public static int prepare(String file, Consumer<String> status) {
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
        progress = 0.05f;
        int request = ++generation;
        var connection = client.getConnection();
        AudioExecutors.IO_EXECUTOR.submit(() -> {
            try {
                Path path = Path.of(file.strip());
                byte[] title = clipTitle(stripExtension(path.getFileName().toString()));
                byte[] audio;
                try (var input = Files.newInputStream(path)) {
                    short[] pcm = PureJavaAudioDecoder.decodeToMono32kPcm(input, DiscTrackData.MAX_DURATION_SEC);
                    audio = ImaAdpcmCodec.encode(pcm, ImaAdpcmCodec.SAMPLE_RATE);
                }
                client.execute(() -> {
                    if (generation != request) return;
                    preparing = false;
                    if (client.getConnection() != connection || !ClientPlayNetworking.canSend(RecordingPacket.TYPE)) return;
                    startUpload(audio, title, status != null, null);
                    if (status != null) status.accept("Отправка записи на сервер…");
                });
            } catch (Exception | LinkageError ex) {
                LOGGER.error("BukkitRecordingClient: failed to prepare local file {}", file, ex);
                client.execute(() -> {
                    if (generation != request) return;
                    preparing = false;
                    progress = 0.0f;
                    String error = ex instanceof LinkageError
                        ? ("Ошибка декодера: " + ex.getClass().getSimpleName())
                        : "Не удалось открыть MP3, AAC или M4A.";
                    if (status != null) status.accept(error);
                    else feedback(error);
                });
            }
        });
        return 1;
    }

    /**
     * Загружает и записывает на сервер Bukkit/Spigot трек или плейлист по URL
     * (VK / Яндекс Музыка / YouTube / SoundCloud) с авто-кодированием в IMA-ADPCM.
     */
    public static int prepareUrl(String url, boolean appendMode, int maxTracks,
                                 Consumer<String> status,
                                 Runnable armOverwrite, Runnable armAppend) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || !ClientPlayNetworking.canSend(RecordingPacket.TYPE)) {
            if (status != null) status.accept("Ошибка: сервер не поддерживает запись Custom Discs");
            return 0;
        }
        if (preparing || upload != null) {
            if (status != null) status.accept("Запись уже готовится или отправляется");
            return 0;
        }
        preparing = true;
        progress = 0.05f;
        int request = ++generation;
        var connection = client.getConnection();

        AudioExecutors.IO_EXECUTOR.submit(() -> {
            try {
                TokenStore tokens = TokenStore.load();
                boolean looksPlaylist = TrackProviders.isPlaylistUrl(url);
                updateStatus(client, request, status, looksPlaylist ? "Раскрытие плейлиста..." : "Загрузка трека...");
                List<String> trackUrls = TrackProviders.expandTrackUrls(url.strip(), tokens, Math.max(1, maxTracks));
                int totalTracks = trackUrls.size();
                int written = 0;
                String lastTitle = "";

                for (int tIdx = 0; tIdx < totalTracks; tIdx++) {
                    if (generation != request) return;
                    String trackUrl = trackUrls.get(tIdx);
                    String prefix = totalTracks > 1 ? ("[" + (tIdx + 1) + "/" + totalTracks + "] ") : "";
                    float base = tIdx / (float) totalTracks;
                    float span = 1.0f / totalTracks;

                    try {
                        updateStatus(client, request, status, prefix + "Получение метаданных...");
                        progress = base + span * 0.15f;
                        var resolved = TrackProviders.resolve(trackUrl, tokens);
                        if (resolved.durationSec() > DiscTrackData.MAX_DURATION_SEC) {
                            throw new IllegalArgumentException("Трек длиннее 15 минут");
                        }

                        updateStatus(client, request, status, prefix + "Кодирование аудио...");
                        progress = base + span * 0.45f;
                        byte[] audio;
                        try (var input = resolved.audioStream()) {
                            short[] pcm = PureJavaAudioDecoder.decodeToMono32kPcm(input, DiscTrackData.MAX_DURATION_SEC);
                            audio = ImaAdpcmCodec.encode(pcm, ImaAdpcmCodec.SAMPLE_RATE);
                        }

                        String displayTitle = resolved.artist().isBlank()
                            ? resolved.title()
                            : (resolved.artist() + " — " + resolved.title());
                        byte[] titleBytes = clipTitle(displayTitle);
                        boolean shouldAppend = appendMode || written > 0;
                        var latch = new java.util.concurrent.CountDownLatch(1);

                        updateStatus(client, request, status, prefix + "Отправка на сервер...");
                        client.execute(() -> {
                            if (generation != request || client.getConnection() != connection
                                || !ClientPlayNetworking.canSend(RecordingPacket.TYPE)) {
                                latch.countDown();
                                return;
                            }
                            if (shouldAppend) armAppend.run();
                            else armOverwrite.run();
                            startUpload(audio, titleBytes, true, latch::countDown);
                        });
                        latch.await(120, java.util.concurrent.TimeUnit.SECONDS);
                        if (generation != request) return;
                        // Даём серверу 1–2 тика сохранить пластинку в слот перед следующим треком плейлиста
                        if (tIdx + 1 < totalTracks) Thread.sleep(150L);
                        written++;
                        lastTitle = displayTitle;
                    } catch (Exception trackEx) {
                        if (totalTracks == 1) throw trackEx;
                    }
                }

                if (written == 0) {
                    throw new IllegalStateException("Не удалось записать ни одного трека");
                }
                final int doneCount = written;
                final String finalTitle = lastTitle;
                client.execute(() -> {
                    if (generation != request) return;
                    preparing = false;
                    progress = 1.0f;
                    if (status != null) {
                        status.accept(doneCount == 1
                            ? ("Готово: " + finalTitle)
                            : ("Готово: записано треков — " + doneCount));
                    }
                });
            } catch (Exception | LinkageError ex) {
                LOGGER.error("BukkitRecordingClient: failed to prepare URL {}", url, ex);
                String msg = ex.getMessage() != null && !ex.getMessage().isBlank()
                    ? (ex instanceof LinkageError ? ex.getClass().getSimpleName() + ": " + ex.getMessage() : ex.getMessage())
                    : ex.getClass().getSimpleName();
                client.execute(() -> {
                    if (generation != request) return;
                    preparing = false;
                    progress = 0.0f;
                    if (status != null) status.accept("Ошибка: " + msg);
                    else feedback("Ошибка: " + msg);
                });
            }
        });
        return 1;
    }

    private static void startUpload(byte[] audio, byte[] title, boolean extended, Runnable onDone) {
        upload = audio;
        offset = 0;
        onUploadFinished = onDone;
        var header = ByteBuffer.allocate(5 + (extended ? title.length : 0))
            .put((byte) 0).putInt(audio.length);
        if (extended) header.put(title);
        ClientPlayNetworking.send(new RecordingPacket(header.array()));
    }

    private static void updateStatus(Minecraft client, int request, Consumer<String> status, String msg) {
        if (status == null) return;
        client.execute(() -> {
            if (generation == request) status.accept(msg);
        });
    }

    private static String stripExtension(String name) {
        int extension = name.lastIndexOf('.');
        return extension > 0 ? name.substring(0, extension) : name;
    }

    private static byte[] clipTitle(String raw) {
        String clean = (raw == null ? "" : raw).replaceAll("\\p{Cntrl}", " ").strip();
        int length = clean.codePointCount(0, clean.length());
        return clean.substring(0, clean.offsetByCodePoints(0, Math.min(60, length)))
            .getBytes(StandardCharsets.UTF_8);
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
            progress = 1.0f;
            Runnable cb = onUploadFinished;
            onUploadFinished = null;
            if (cb != null) cb.run();
        }
    }

    public static void reset() {
        generation++;
        upload = null;
        preparing = false;
        progress = 0.0f;
        Runnable cb = onUploadFinished;
        onUploadFinished = null;
        if (cb != null) cb.run();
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
