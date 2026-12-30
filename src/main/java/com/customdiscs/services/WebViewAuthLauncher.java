package com.customdiscs.services;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;

/**
 * Запускает лёгкий нативный Windows WebView2-хелпер (AuthHelper.exe, без .NET),
 * вшитый прямо в JAR и автоматически распаковываемый в config/customdiscs/authhelper/.
 */
public final class WebViewAuthLauncher {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    public static final String EMBEDDED_RESOURCE = "/assets/customdiscs/bin/win-x64/AuthHelper.exe";

    private WebViewAuthLauncher() {}

    public static boolean isWindows() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return os.contains("win");
    }

    public static boolean hasEmbeddedHelper() {
        return WebViewAuthLauncher.class.getResource(EMBEDDED_RESOURCE) != null;
    }

    /**
     * Извлекает вшитый AuthHelper.exe в указанный путь, только если файла ещё нет
     * или его SHA-256 отличается от версии внутри JAR.
     */
    public static Path extractEmbeddedIfNeeded(Path target) throws IOException {
        byte[] embedded;
        try (InputStream in = WebViewAuthLauncher.class.getResourceAsStream(EMBEDDED_RESOURCE)) {
            if (in == null) {
                throw new IOException("Вшитый ресурс " + EMBEDDED_RESOURCE + " не найден в JAR");
            }
            embedded = in.readAllBytes();
        }
        String embeddedHash = sha256Hex(embedded);
        if (Files.isRegularFile(target)) {
            try {
                byte[] existing = Files.readAllBytes(target);
                if (embeddedHash.equals(sha256Hex(existing))) {
                    return target;
                }
            } catch (IOException ignored) {
                // Попробуем перезаписать ниже
            }
        }
        Path parent = target.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path tmp = target.resolveSibling("AuthHelper.exe.tmp");
        try {
            Files.write(tmp, embedded);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } catch (IOException e) {
            try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
            throw e;
        }
    }

    private static String sha256Hex(byte[] bytes) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    private static Optional<Path> findExternalHelperExe() {
        Path configDir = FabricLoader.getInstance().getConfigDir().resolve("customdiscs");
        Path[] candidates = {
            configDir.resolve("authhelper").resolve("AuthHelper.exe"),
            configDir.resolve("AuthHelper.exe"),
            FabricLoader.getInstance().getGameDir().resolve("tools").resolve("AuthHelper").resolve("AuthHelper.exe")
        };
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) return Optional.of(p);
        }
        return Optional.empty();
    }

    public static Optional<Path> findHelperExe() {
        if (isWindows() && hasEmbeddedHelper()) {
            Path target = FabricLoader.getInstance().getConfigDir()
                .resolve("customdiscs").resolve("authhelper").resolve("AuthHelper.exe");
            try {
                return Optional.of(extractEmbeddedIfNeeded(target));
            } catch (IOException ignored) {
                // Фолбэк на внешний файл, если распаковка не удалась (например, файл занят)
            }
        }
        return findExternalHelperExe();
    }

    public static boolean isAvailable() {
        return isWindows() && (hasEmbeddedHelper() || findExternalHelperExe().isPresent());
    }

    /** Блокирующий вызов (запускать в виртуальном потоке!). Возвращает полученный URL или Cookie-строку. */
    public static String runAuth(String mode) throws IOException, InterruptedException {
        Path exe = findHelperExe().orElseThrow(() ->
            new IOException("AuthHelper.exe не найден в JAR или config/customdiscs/authhelper/"));
        Path outFile = Files.createTempFile("customdiscs_auth_", ".txt");
        try {
            ProcessBuilder pb = new ProcessBuilder(
                exe.toAbsolutePath().toString(),
                "--mode", mode,
                "--out", outFile.toAbsolutePath().toString()
            );
            pb.directory(exe.getParent().toFile());
            Process proc = pb.start();
            int exit = proc.waitFor();
            if (exit != 0) {
                LOGGER.warn("AuthHelper exited with code {} (mode={})", exit, mode);
                throw new IOException("Окно входа закрыто без получения данных (код " + exit + ")");
            }
            String result = Files.readString(outFile, StandardCharsets.UTF_8);
            if (result.startsWith("\uFEFF")) {
                result = result.substring(1);
            }
            result = result.trim();
            if (result.isEmpty()) {
                throw new IOException("AuthHelper не вернул токен/cookies");
            }
            return result;
        } finally {
            try { Files.deleteIfExists(outFile); } catch (IOException ignored) {}
        }
    }
}
