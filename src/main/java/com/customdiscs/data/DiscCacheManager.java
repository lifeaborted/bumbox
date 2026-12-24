// src/main/java/com/customdiscs/data/DiscCacheManager.java
package com.customdiscs.data;

import net.fabricmc.loader.api.FabricLoader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public final class DiscCacheManager {
    private static final long MAX_CACHE_BYTES = 500L * 1024L * 1024L; // 500 МБ
    private static final Pattern VALID_SHA = Pattern.compile("^[0-9a-f]{64}$");

    private static volatile DiscCacheManager serverInstance;
    private static final DiscCacheManager CLIENT_INSTANCE = new DiscCacheManager(
        FabricLoader.getInstance().getGameDir().resolve("custom_discs_cache")
    );

    private final Path dir;
    private final Map<String, PartialFile> incoming = new ConcurrentHashMap<>();

    private static final class PartialFile {
        final byte[][] chunks;
        int received = 0;

        PartialFile(int total) {
            this.chunks = new byte[total][];
        }

        synchronized byte[] putAndCheckComplete(int idx, byte[] data) {
            if (idx < 0 || idx >= chunks.length) return null;
            if (chunks[idx] == null) received++;
            chunks[idx] = data;
            if (received < chunks.length) return null;

            ByteArrayOutputStream out = new ByteArrayOutputStream(chunks.length * 24 * 1024);
            for (byte[] c : chunks) {
                if (c != null) out.writeBytes(c);
            }
            return out.toByteArray();
        }
    }

    private DiscCacheManager(Path dir) {
        this.dir = dir;
        try {
            Files.createDirectories(dir);
            // Чистка зависших временных файлов после аварийного завершения
            try (var tmpFiles = Files.newDirectoryStream(dir, "*.tmp")) {
                for (Path tmp : tmpFiles) {
                    Files.deleteIfExists(tmp);
                }
            }
        } catch (IOException ignored) {}
    }

    public static void initServer(Path worldDir) {
        serverInstance = new DiscCacheManager(worldDir.resolve("custom_discs"));
    }

    public static DiscCacheManager serverCache() {
        return serverInstance;
    }

    public static DiscCacheManager clientCache() {
        return CLIENT_INSTANCE;
    }

    public Path filePath(String sha256) {
        if (sha256 == null || !VALID_SHA.matcher(sha256).matches()) {
            throw new IllegalArgumentException("Некорректный SHA-256");
        }
        return dir.resolve(sha256 + ".adpcm");
    }

    public boolean exists(String sha256) {
        try {
            return Files.isRegularFile(filePath(sha256), LinkOption.NOFOLLOW_LINKS);
        } catch (Exception e) {
            return false;
        }
    }

    public Optional<Path> touchAndGet(String sha256) {
        try {
            Path p = filePath(sha256);
            if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
            Files.setLastModifiedTime(p, FileTime.from(Instant.now())); // Честный LRU
            return Optional.of(p);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    public byte[] readAllBytes(String sha256) {
        return touchAndGet(sha256).map(p -> {
            try { return Files.readAllBytes(p); } catch (IOException e) { return null; }
        }).orElse(null);
    }

    public synchronized void put(String sha256, byte[] bytes) throws IOException {
        Files.createDirectories(dir);
        Path target = filePath(sha256);
        Path tmp = dir.resolve(sha256 + ".tmp");
        try {
            Files.write(tmp, bytes, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
        evictIfNeeded();
    }

    /** Принимает очередной чанк. Возвращает true, когда файл полностью собран и сохранён. */
    public boolean acceptChunk(String sha256, int index, int total, byte[] data) {
        if (total <= 0 || total > 4096 || !VALID_SHA.matcher(sha256).matches()) return false;
        PartialFile pf = incoming.computeIfAbsent(sha256, k -> new PartialFile(total));
        byte[] complete = pf.putAndCheckComplete(index, data);
        if (complete == null) return false;
        incoming.remove(sha256);
        try {
            put(sha256, complete);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private void evictIfNeeded() {
        try (var stream = Files.list(dir)) {
            List<Path> files = stream
                .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) && p.toString().endsWith(".adpcm"))
                .toList();
            long totalSize = 0;
            record Entry(Path path, long size, long mtime) {}
            List<Entry> entries = new ArrayList<>();
            for (Path f : files) {
                long s = Files.size(f);
                long t = Files.getLastModifiedTime(f).toMillis();
                totalSize += s;
                entries.add(new Entry(f, s, t));
            }
            if (totalSize <= MAX_CACHE_BYTES) return;
            entries.sort(Comparator.comparingLong(Entry::mtime));
            for (Entry e : entries) {
                if (totalSize <= MAX_CACHE_BYTES) break;
                if (Files.deleteIfExists(e.path)) totalSize -= e.size;
            }
        } catch (IOException ignored) {}
    }
}
