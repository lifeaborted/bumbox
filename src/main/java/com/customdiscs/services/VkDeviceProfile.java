package com.customdiscs.services;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Константы, User-Agent'ы, генерация device_id и MD5-подпись запросов VK.
 * Перенесено из VkDeviceManager.{h,cpp} и VkClient.cpp аудиоплеера.
 */
public final class VkDeviceProfile {
    public static final String API_BASE = "https://api.vk.ru";
    public static final String CLIENT_ID = "2274003";
    public static final String CLIENT_SECRET = "hHbZxrka2uZ6jB1inYsH";
    public static final String KATE_CLIENT_ID = "2685278";
    public static final String KATE_OAUTH_URL =
        "https://oauth.vk.com/authorize?client_id=2685278&display=page"
        + "&redirect_uri=https://oauth.vk.com/blank.html"
        + "&scope=audio,video,offline&response_type=token&v=5.131";
    public static final String VK_HOST_CLIENT_ID = "6287487";
    public static final String VK_HOST_URL = "https://vkhost.github.io/";

    public static final String API_VERSION_AUTH = "5.272";
    public static final String API_VERSION_AUDIO = "5.87";
    public static final String API_VERSION_CATALOG = "5.129";
    public static final String API_VERSION_KATE_FALLBACK = "5.131";

    public static final String UA_AUTH =
        "VKAndroidApp/8.183-54468 (Android 14; SDK 34; arm64-v8a; Google; Pixel 7; ru; 2400x1080)";
    public static final String UA_AUDIO =
        "VKAndroidApp/8.96-22758 (Android 14; SDK 34; arm64-v8a; Google; Pixel 7; ru; 2400x1080)";
    public static final String UA_GENERAL =
        "VKAndroidApp/8.108-26257 (Android 14; SDK 34; arm64-v8a; Google; Pixel 7; ru; 2400x1080)";
    public static final String UA_KATE =
        "KateMobileAndroid/133.10-622 (Android 14; SDK 34; arm64-v8a; Google Pixel 7; ru)";

    private static final SecureRandom RANDOM = new SecureRandom();

    private VkDeviceProfile() {}

    /** Формат "%016llx:%s" как в VkDeviceManager::LoadOrGenerate(). */
    public static String generateDeviceId() {
        long r64 = RANDOM.nextLong();
        String hexPrefix = String.format("%016x", r64);
        String uuidPart = UUID.randomUUID().toString().replace("-", "");
        return hexPrefix + ":" + uuidPart;
    }

    /** MD5("/method/" + method + "?" + k=v&... + secret) как в VkClient::CalculateSig(). */
    public static String calculateSig(String method, List<Map.Entry<String, String>> params, String secret) {
        if (secret == null || secret.isEmpty()) return "";
        StringBuilder src = new StringBuilder("/method/").append(method).append('?');
        for (int i = 0; i < params.size(); i++) {
            if (i > 0) src.append('&');
            Map.Entry<String, String> e = params.get(i);
            src.append(e.getKey()).append('=').append(e.getValue());
        }
        src.append(secret);
        return md5(src.toString());
    }

    public static String md5(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("MD5 unavailable", e);
        }
    }
}
