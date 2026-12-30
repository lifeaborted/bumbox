// src/main/java/com/customdiscs/data/TokenStore.java
package com.customdiscs.data;

import com.customdiscs.services.VkDeviceProfile;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;

public record TokenStore(
    String vkToken,
    String vkSecret,
    String vkUserId,
    String vkDeviceId,
    String vkTrustedHash,
    String vkTokenSource,
    long vkExpiresAt,
    String vkWebCookies,
    String yandexToken,
    String yandexUserId,
    String youtubeCookies,
    String soundcloudProfile
) {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance()
        .getConfigDir().resolve("customdiscs_secrets.json");

    public static TokenStore empty() {
        return new TokenStore("", "", "", "", "", "", 0L, "", "", "", "", "");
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
                nonNull(parsed.vkDeviceId),
                nonNull(parsed.vkTrustedHash),
                nonNull(parsed.vkTokenSource),
                Math.max(0L, parsed.vkExpiresAt),
                nonNull(parsed.vkWebCookies),
                nonNull(parsed.yandexToken),
                nonNull(parsed.yandexUserId),
                nonNull(parsed.youtubeCookies),
                nonNull(parsed.soundcloudProfile)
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

    public String ensureVkDeviceId() {
        if (!vkDeviceId.isBlank()) return vkDeviceId;
        return VkDeviceProfile.generateDeviceId();
    }

    public TokenStore withVk(String token, String secret, String userId) {
        return withVk(token, secret, userId, vkDeviceId, vkTrustedHash, vkTokenSource, 0L, "");
    }

    public TokenStore withVk(
        String token,
        String secret,
        String userId,
        String deviceId,
        String trustedHash,
        String tokenSource,
        long expiresAt
    ) {
        return withVk(token, secret, userId, deviceId, trustedHash, tokenSource, expiresAt, "");
    }

    public TokenStore withVk(
        String token,
        String secret,
        String userId,
        String deviceId,
        String trustedHash,
        String tokenSource,
        long expiresAt,
        String webCookies
    ) {
        return new TokenStore(
            nonNull(token),
            nonNull(secret),
            nonNull(userId),
            nonNull(deviceId),
            nonNull(trustedHash),
            nonNull(tokenSource),
            Math.max(0L, expiresAt),
            nonNull(webCookies),
            yandexToken,
            yandexUserId,
            youtubeCookies,
            soundcloudProfile
        );
    }

    public TokenStore withRefreshedVkToken(String newToken, long newExpiresAt) {
        return withRefreshedVkToken(newToken, newExpiresAt, vkWebCookies);
    }

    public TokenStore withRefreshedVkToken(String newToken, long newExpiresAt, String updatedWebCookies) {
        return new TokenStore(
            nonNull(newToken),
            vkSecret,
            vkUserId,
            vkDeviceId,
            vkTrustedHash,
            vkTokenSource,
            Math.max(0L, newExpiresAt),
            nonNull(updatedWebCookies),
            yandexToken,
            yandexUserId,
            youtubeCookies,
            soundcloudProfile
        );
    }

    public TokenStore withVkDeviceId(String deviceId) {
        return new TokenStore(
            vkToken, vkSecret, vkUserId, nonNull(deviceId), vkTrustedHash,
            vkTokenSource, vkExpiresAt, vkWebCookies, yandexToken, yandexUserId, youtubeCookies, soundcloudProfile
        );
    }

    public TokenStore withYandex(String token) {
        return withYandex(token, "");
    }

    public TokenStore withYandex(String token, String userId) {
        return new TokenStore(
            vkToken, vkSecret, vkUserId, vkDeviceId, vkTrustedHash,
            vkTokenSource, vkExpiresAt, vkWebCookies, nonNull(token), nonNull(userId), youtubeCookies, soundcloudProfile
        );
    }

    public TokenStore withYoutubeCookies(String cookies) {
        return new TokenStore(
            vkToken, vkSecret, vkUserId, vkDeviceId, vkTrustedHash,
            vkTokenSource, vkExpiresAt, vkWebCookies, yandexToken, yandexUserId, nonNull(cookies), soundcloudProfile
        );
    }

    public TokenStore withSoundcloudProfile(String profile) {
        return new TokenStore(
            vkToken, vkSecret, vkUserId, vkDeviceId, vkTrustedHash,
            vkTokenSource, vkExpiresAt, vkWebCookies, yandexToken, yandexUserId, youtubeCookies, nonNull(profile)
        );
    }

    public boolean hasVk() { return !vkToken.isBlank(); }
    public boolean canRefreshVk() { return !vkSecret.isBlank() || !vkWebCookies.isBlank(); }
    public boolean isVkExpired() {
        return vkExpiresAt > 0L && Instant.now().getEpochSecond() >= vkExpiresAt - 60L;
    }
    public boolean hasYandex() { return !yandexToken.isBlank(); }
    public boolean hasYoutubeCookies() { return !youtubeCookies.isBlank(); }
    public boolean hasSoundcloudProfile() { return !soundcloudProfile.isBlank(); }

    private static String nonNull(String s) {
        if (s == null) return "";
        return s.startsWith("\uFEFF") ? s.substring(1).trim() : s;
    }
}
