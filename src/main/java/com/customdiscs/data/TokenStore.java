// src/main/java/com/customdiscs/data/TokenStore.java
package com.customdiscs.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;

public record TokenStore(
    String vkToken,
    String vkSecret,
    String vkUserId,
    String yandexToken
) {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance()
        .getConfigDir().resolve("customdiscs_secrets.json");

    public static TokenStore empty() {
        return new TokenStore("", "", "", "");
    }

    public static TokenStore load() {
        if (!Files.exists(FILE)) return empty();
        try {
            String json = Files.readString(FILE, StandardCharsets.UTF_8);
            TokenStore parsed = GSON.fromJson(json, TokenStore.class);
            if (parsed == null) return empty();
            return new TokenStore(
                nonNull(parsed.vkToken),
                nonNull(parsed.vkSecret),
                nonNull(parsed.vkUserId),
                nonNull(parsed.yandexToken)
            );
        } catch (Exception e) {
            return empty();
        }
    }

    public void save() throws IOException {
        Files.createDirectories(FILE.getParent());
        Files.writeString(FILE, GSON.toJson(this), StandardCharsets.UTF_8,
            StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        try {
            Files.setPosixFilePermissions(FILE, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) {}
    }

    public TokenStore withVk(String token, String secret, String userId) {
        return new TokenStore(token, secret, userId, yandexToken);
    }

    public TokenStore withYandex(String token) {
        return new TokenStore(vkToken, vkSecret, vkUserId, token);
    }

    public boolean hasVk() { return !vkToken.isBlank(); }
    public boolean hasYandex() { return !yandexToken.isBlank(); }

    private static String nonNull(String s) { return s == null ? "" : s; }
}
