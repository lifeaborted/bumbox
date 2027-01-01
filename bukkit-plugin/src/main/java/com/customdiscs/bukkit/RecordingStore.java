package com.customdiscs.bukkit;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;

final class RecordingStore implements PluginMessageListener {
    static final String CHANNEL = "customdiscs:bukkit_record_v1";
    private static final int CHUNK_LIMIT = 16384;
    private static final int MAX_SAMPLES = 15 * 60 * DiscPlayback.RATE;
    private static final int MAX_BYTES = DiscPlayback.HEADER_BYTES
        + ((MAX_SAMPLES + DiscPlayback.BLOCK_SAMPLES - 1) / DiscPlayback.BLOCK_SAMPLES) * DiscPlayback.BLOCK_BYTES;
    private final Path directory;
    private final Map<UUID, Upload> uploads = new HashMap<>();
    private final BiPredicate<Location, UUID> recorderExists;
    
    private long tick;

    RecordingStore(CustomDiscsPlugin plugin, BiPredicate<Location, UUID> recorderExists) {
        directory = plugin.getDataFolder().toPath().resolve("recordings");
        this.recorderExists = recorderExists;
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, CHANNEL, this);
    }

    void arm(Player player, Location recorder, UUID recorderId, BiPredicate<Player, UUID> complete) {
        arm(player, owner -> owner.getWorld() == recorder.getWorld()
            && owner.getLocation().distanceSquared(recorder) <= 64 && recorderExists.test(recorder, recorderId), complete);
    }

    void arm(Player player, java.util.function.Predicate<Player> available, BiPredicate<Player, UUID> complete) {
        cancel(player.getUniqueId());
        uploads.put(player.getUniqueId(), new Upload(available, tick + 2400, complete));
    }

    Path file(UUID id) {
        return directory.resolve(id + ".vkad");
    }

    private final Map<String, Track> metadata = new java.util.LinkedHashMap<>(128, 0.75f, true);

    Track metadata(String id) {
        var existing = metadata.get(id);
        if (existing != null) return existing;
        try {
            UUID uuid = UUID.fromString(id);
            int length;
            try (var audio = new java.io.RandomAccessFile(file(uuid).toFile(), "r")) {
                audio.seek(8);
                length = (Integer.reverseBytes(audio.readInt()) + DiscPlayback.RATE - 1) / DiscPlayback.RATE;
            }
            Path titleFile = directory.resolve(uuid + ".title");
            String title = Files.exists(titleFile) ? Files.readString(titleFile) : "";
            var result = new Track(title, length);
            metadata.put(id, result);
            if (metadata.size() > 1024) metadata.remove(metadata.keySet().iterator().next());
            return result;
        } catch (IOException | IllegalArgumentException ex) {
            return new Track("", 0);
        }
    }

    record Track(String title, int seconds) {}

    void tick() {
        tick++;
        var iterator = uploads.values().iterator();
        while (iterator.hasNext()) {
            Upload upload = iterator.next();
            if (tick >= upload.deadline) {
                discard(upload);
                iterator.remove();
            }
        }
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] payload) {
        Upload upload = uploads.get(player.getUniqueId());
        if (upload == null || payload.length == 0 || payload.length > CHUNK_LIMIT + 1) return;
        try {
            if (!upload.available.test(player)) throw new IOException("Устройство больше недоступно.");
            switch (payload[0]) {
                case 0 -> begin(upload, payload);
                case 1 -> append(upload, payload);
                case 2 -> finish(player, upload, payload);
                default -> throw new IOException("Неизвестный пакет записи.");
            }
        } catch (IOException ex) {
            cancel(player.getUniqueId());
            player.sendMessage("Custom Discs. Запись прервана. " + ex.getMessage());
        }
    }

    private void begin(Upload upload, byte[] payload) throws IOException {
        if (payload.length < 5 || payload.length > 245 || upload.out != null) throw new IOException("Некорректное начало записи.");
        int length = ByteBuffer.wrap(payload, 1, 4).getInt();
        if (length <= DiscPlayback.HEADER_BYTES || length > MAX_BYTES) throw new IOException("Слишком большой файл.");
        upload.title = new String(payload, 5, payload.length - 5, java.nio.charset.StandardCharsets.UTF_8)
            .replaceAll("\\p{Cntrl}", " ").strip();
        Files.createDirectories(directory);
        upload.temp = Files.createTempFile(directory, "recording-", ".tmp");
        upload.out = Files.newOutputStream(upload.temp);
        upload.remaining = length;
    }

    private static void append(Upload upload, byte[] payload) throws IOException {
        int length = payload.length - 1;
        if (upload.out == null || length == 0 || length > upload.remaining) throw new IOException("Неполная запись.");
        if (upload.first) {
            validateHeader(payload, upload.remaining);
            upload.first = false;
        }
        upload.out.write(payload, 1, length);
        upload.remaining -= length;
    }

    private static void validateHeader(byte[] payload, int totalBytes) throws IOException {
        if (payload.length < DiscPlayback.HEADER_BYTES + 1) throw new IOException("Неполный заголовок записи.");
        var header = ByteBuffer.wrap(payload, 1, DiscPlayback.HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        int magic = header.getInt();
        int rate = header.getInt();
        int samples = header.getInt();
        if (magic != 0x44414B56 || rate != DiscPlayback.RATE || samples <= 0 || samples > MAX_SAMPLES
            || totalBytes != DiscPlayback.HEADER_BYTES
                + ((samples + DiscPlayback.BLOCK_SAMPLES - 1) / DiscPlayback.BLOCK_SAMPLES) * DiscPlayback.BLOCK_BYTES) {
            throw new IOException("Некорректный формат записи.");
        }
    }

    private void finish(Player player, Upload upload, byte[] payload) throws IOException {
        if (payload.length != 1 || upload.out == null || upload.remaining != 0) throw new IOException("Неполная запись.");
        upload.out.close();
        upload.out = null;
        UUID id = UUID.randomUUID();
        Files.move(upload.temp, file(id), StandardCopyOption.ATOMIC_MOVE);
        Path title = directory.resolve(id + ".title");
        try {
            if (!upload.title.isBlank()) Files.writeString(title, upload.title);
            if (upload.complete.test(player, id)) return;
            player.sendMessage("Устройство или слот изменились во время загрузки.");
        } catch (IOException | RuntimeException ex) {
            Files.deleteIfExists(file(id));
            Files.deleteIfExists(title);
            throw ex;
        } finally {
            uploads.remove(player.getUniqueId());
        }
        Files.deleteIfExists(file(id));
        Files.deleteIfExists(title);
    }

    void deleteBroadcast(UUID id) {
        metadata.remove(id.toString());
        try {
            Files.deleteIfExists(file(id));
            Files.deleteIfExists(directory.resolve(id + ".title"));
        } catch (IOException ignored) {
        }
    }

    void cancel(UUID player) {
        Upload upload = uploads.remove(player);
        if (upload != null) discard(upload);
    }

    void close() {
        uploads.values().forEach(RecordingStore::discard);
        uploads.clear();
    }

    private static void discard(Upload upload) {
        try {
            if (upload.out != null) upload.out.close();
            if (upload.temp != null) Files.deleteIfExists(upload.temp);
        } catch (IOException ignored) {
        }
    }

    private static final class Upload {
        final java.util.function.Predicate<Player> available;
        final long deadline;
        final BiPredicate<Player, UUID> complete;
        String title;
        Path temp;
        OutputStream out;
        int remaining;
        boolean first = true;

        Upload(java.util.function.Predicate<Player> available, long deadline, BiPredicate<Player, UUID> complete) {
            this.available = available;
            this.deadline = deadline;
            this.complete = complete;
        }
    }
}
