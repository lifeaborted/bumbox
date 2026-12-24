// src/main/java/com/customdiscs/services/VkAuthClient.java
package com.customdiscs.services;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

public final class VkAuthClient {
    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10)).build();
    private static final String CLIENT_ID = "2274003";
    private static final String CLIENT_SECRET = "hHbZxrka2uZ6jB1inYsH";
    private static final String USER_AGENT = "VKAndroidApp/7.26-13564 (Android 12; SDK 31; arm64-v8a; ru)";

    public sealed interface AuthResult {
        record Success(String accessToken, String secret, String userId) implements AuthResult {}
        record Need2FA(String validationType, String phoneMask) implements AuthResult {}
        record NeedCaptcha(String captchaSid, String captchaImgUrl) implements AuthResult {}
        record Error(String message) implements AuthResult {}
    }

    public static AuthResult login(
        String username,
        String password,
        String twoFactorCode,
        String captchaSid,
        String captchaKey
    ) {
        try {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("grant_type", "password");
            params.put("client_id", CLIENT_ID);
            params.put("client_secret", CLIENT_SECRET);
            params.put("username", username);
            params.put("password", password);
            params.put("v", "5.131");
            params.put("2fa_supported", "1");
            params.put("scope", "audio,offline");

            if (twoFactorCode != null && !twoFactorCode.isBlank()) {
                params.put("code", twoFactorCode.trim());
            }
            if (captchaSid != null && !captchaSid.isBlank() && captchaKey != null && !captchaKey.isBlank()) {
                params.put("captcha_sid", captchaSid);
                params.put("captcha_key", captchaKey.trim());
            }

            String form = params.entrySet().stream()
                .map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
                .collect(Collectors.joining("&"));

            HttpRequest req = HttpRequest.newBuilder(URI.create("https://oauth.vk.com/token"))
                .timeout(Duration.ofSeconds(15))
                .header("User-Agent", USER_AGENT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build();

            String body = HTTP.send(req, HttpResponse.BodyHandlers.ofString()).body();
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();

            if (json.has("access_token")) {
                String token = json.get("access_token").getAsString();
                String secret = json.has("secret") ? json.get("secret").getAsString() : "";
                String userId = json.has("user_id") ? json.get("user_id").getAsString() : "";
                return new AuthResult.Success(token, secret, userId);
            }

            String error = json.has("error") ? json.get("error").getAsString() : "unknown";
            return switch (error) {
                case "need_validation" -> new AuthResult.Need2FA(
                    getStr(json, "validation_type", "2fa_app"),
                    getStr(json, "phone_mask", "")
                );
                case "need_captcha" -> new AuthResult.NeedCaptcha(
                    getStr(json, "captcha_sid", ""),
                    getStr(json, "captcha_img", "")
                );
                default -> new AuthResult.Error(getStr(json, "error_description", error));
            };
        } catch (Exception e) {
            return new AuthResult.Error("Сеть: " + e.getMessage());
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String getStr(JsonObject obj, String key, String def) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : def;
    }
}
