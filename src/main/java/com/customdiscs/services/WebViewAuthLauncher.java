package com.customdiscs.services;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Запускает лёгкий внешний Windows WebView2-хелпер (AuthHelper.exe),
 * использующий системный Edge WebView2 Runtime (без встроенного Chromium).
 */
public final class WebViewAuthLauncher {
    private WebViewAuthLauncher() {}

    public static Optional<Path> findHelperExe() {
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

    public static boolean isAvailable() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        return os.contains("win") && findHelperExe().isPresent();
    }

    /** Блокирующий вызов (запускать в виртуальном потоке!). Возвращает полученный URL или Cookie-строку. */
    public static String runAuth(String mode) throws IOException, InterruptedException {
        Path exe = findHelperExe().orElseThrow(() ->
            new IOException("AuthHelper.exe не найден в config/customdiscs/authhelper/"));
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
                throw new IOException("Окно входа закрыто без получения данных");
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
