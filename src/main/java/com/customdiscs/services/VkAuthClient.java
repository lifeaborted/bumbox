// src/main/java/com/customdiscs/services/VkAuthClient.java
package com.customdiscs.services;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Авторизация и автопродление токена VK:
 * 1) QR-код с Android client_id = 2274003 (get_anonym_token -> auth.getAuthCode -> auth.checkAuthCode)
 * 2) Вставка URL/токена с vkhost.github.io (VK Admin, client_id = 6121396)
 * 3) Обмен токена на common_token (secret) через auth.getExchangeToken и
 *    автопродление через auth.refreshTokens (логика VkAuthService.cpp).
 */
public final class VkAuthClient {
    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();

    private static final Pattern TOKEN_PARAM = Pattern.compile("(?:^|[#?&])access_token=([^&#\\s]+)");
    private static final Pattern EXPIRES_PARAM = Pattern.compile("(?:^|[#?&])expires_in=(\\d+)");
    private static final Pattern USER_ID_PARAM = Pattern.compile("(?:^|[#?&])user_id=(\\d+)");
    private static final Pattern SECRET_PARAM = Pattern.compile("(?:^|[#?&])secret=([^&#\\s]+)");

    public record ParsedVkHost(String accessToken, String secret, String userId, long expiresAt) {}

    public record QrSession(
        String authHash,
        String authUrl,
        String authCode,
        String anonymToken,
        int expiresInSec
    ) {}

    public record TokenBundle(String accessToken, String secret, String userId, String trustedHash, long expiresAt) {}

    public sealed interface QrPollResult {
        record Pending() implements QrPollResult {}
        record Scanned() implements QrPollResult {}
        record Success(TokenBundle bundle) implements QrPollResult {}
        record Expired(String reason) implements QrPollResult {}
        record Error(String message) implements QrPollResult {}
    }

    public record RefreshResult(boolean ok, String accessToken, long expiresAt, String error) {}

    public record ValidationResult(boolean ok, String userId, String error) {}

    /** Извлекает access_token (и опционально user_id/expires_in/secret) из redirect-ссылки vkhost.github.io или сырого токена. */
    public static ParsedVkHost parseVkHostInput(String rawInput) {
        if (rawInput == null) return null;
        String input = rawInput.trim();
        if (input.isEmpty()) return null;

        Matcher tm = TOKEN_PARAM.matcher(input);
        String token;
        if (tm.find()) {
            token = urlDecode(tm.group(1)).trim();
        } else if (!input.contains("://") && !input.contains("=") && !input.contains(" ") && input.length() >= 20) {
            token = input;
        } else {
            return null;
        }
        if (token.isEmpty()) return null;

        String userId = "";
        Matcher um = USER_ID_PARAM.matcher(input);
        if (um.find()) userId = um.group(1);

        String secret = "";
        Matcher sm = SECRET_PARAM.matcher(input);
        if (sm.find()) secret = urlDecode(sm.group(1)).trim();

        long expiresAt = 0L;
        Matcher em = EXPIRES_PARAM.matcher(input);
        if (em.find()) {
            try {
                long expiresIn = Long.parseLong(em.group(1));
                if (expiresIn > 0L) {
                    expiresAt = Instant.now().getEpochSecond() + expiresIn;
                }
            } catch (NumberFormatException ignored) {}
        }

        return new ParsedVkHost(token, secret, userId, expiresAt);
    }

    /** Шаг 1: получение анонимного токена устройства (VkAuthService::FetchAnonymToken). */
    public static String fetchAnonymToken(String deviceId) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("client_id", VkDeviceProfile.CLIENT_ID);
        params.put("client_secret", VkDeviceProfile.CLIENT_SECRET);
        params.put("app_id", VkDeviceProfile.CLIENT_ID);
        params.put("v", VkDeviceProfile.API_VERSION_AUTH);
        params.put("lang", "ru");
        params.put("https", "1");
        params.put("device_id", deviceId);

        JsonObject root = postForm(VkDeviceProfile.API_BASE + "/oauth/get_anonym_token", params, null);
        if (root.has("token") && !root.get("token").isJsonNull()) {
            return root.get("token").getAsString();
        }
        String err = extractError(root);
        throw new IllegalStateException("Не удалось получить анонимный токен VK: " + err);
    }

    /** Шаг 2: запуск QR-авторизации с Android client_id = 2274003. */
    public static QrSession startQrAuth(String deviceId) throws Exception {
        String anonymToken = fetchAnonymToken(deviceId);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("device_name", "CustomDiscs Minecraft");
        params.put("client_id", VkDeviceProfile.CLIENT_ID);
        params.put("force_regenerate", "1");
        params.put("auth_code_flow", "1");
        params.put("access_token", anonymToken);
        params.put("v", VkDeviceProfile.API_VERSION_AUTH);
        params.put("lang", "ru");
        params.put("https", "1");

        JsonObject root = postForm(
            VkDeviceProfile.API_BASE + "/method/auth.getAuthCode",
            params,
            anonymToken
        );
        if (root.has("error")) {
            throw new IllegalStateException("auth.getAuthCode: " + extractError(root));
        }
        JsonObject resp = root.has("response") && root.get("response").isJsonObject()
            ? root.getAsJsonObject("response") : new JsonObject();

        String authHash = getStr(resp, "auth_hash", "");
        String authUrl = getStr(resp, "auth_url", "");
        String authCode = getStr(resp, "auth_code", "");
        int expiresIn = getInt(resp, "expires_in", 180);

        if (authUrl.isEmpty() && !authCode.isEmpty()) {
            authUrl = "https://id.vk.ru/qr?c=" + enc(authCode);
        }
        if (authHash.isEmpty() || authUrl.isEmpty()) {
            throw new IllegalStateException("VK не вернул данные QR-кода: " + root);
        }
        return new QrSession(authHash, authUrl, authCode, anonymToken, expiresIn);
    }

    /** Шаг 3: опрос статуса QR-кода и получение access_token + common_token (secret). */
    public static QrPollResult pollQrAuth(QrSession session, String deviceId) {
        try {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("auth_hash", session.authHash());
            params.put("client_id", VkDeviceProfile.CLIENT_ID);
            params.put("v", VkDeviceProfile.API_VERSION_AUTH);
            params.put("lang", "ru");
            params.put("https", "1");
            params.put("access_token", session.anonymToken());

            JsonObject root = postForm(
                VkDeviceProfile.API_BASE + "/method/auth.checkAuthCode",
                params,
                session.anonymToken()
            );
            if (root.has("error")) {
                return new QrPollResult.Error(extractError(root));
            }
            JsonObject resp = root.has("response") && root.get("response").isJsonObject()
                ? root.getAsJsonObject("response") : new JsonObject();
            int status = getInt(resp, "status", 0);

            return switch (status) {
                case 0 -> new QrPollResult.Pending();
                case 1 -> new QrPollResult.Scanned();
                case 2 -> completeQrAuth(resp, deviceId);
                case 3 -> new QrPollResult.Expired("Вход по QR отменён");
                case 4 -> new QrPollResult.Expired("QR-код истёк, сгенерируйте новый");
                default -> new QrPollResult.Pending();
            };
        } catch (Exception e) {
            return new QrPollResult.Error("Сеть: " + e.getMessage());
        }
    }

    private static QrPollResult completeQrAuth(JsonObject resp, String deviceId) throws Exception {
        String accessToken = getStr(resp, "access_token", "");
        String userId = getStr(resp, "user_id", "");
        String trustedHash = getStr(resp, "trusted_hash", "");
        long expiresAt = parseExpiresAt(resp);

        if (accessToken.isEmpty() && resp.has("super_app_token")) {
            String superAppToken = getStr(resp, "super_app_token", "");
            if (!superAppToken.isEmpty()) {
                Map<String, String> tokenParams = new LinkedHashMap<>();
                tokenParams.put("grant_type", "super_app_token");
                tokenParams.put("super_app_token", superAppToken);
                tokenParams.put("client_id", VkDeviceProfile.CLIENT_ID);
                tokenParams.put("client_secret", VkDeviceProfile.CLIENT_SECRET);
                tokenParams.put("scope", "all");
                tokenParams.put("device_id", deviceId);
                tokenParams.put("v", VkDeviceProfile.API_VERSION_AUTH);
                tokenParams.put("lang", "ru");
                tokenParams.put("https", "1");
                JsonObject oauth = postForm(VkDeviceProfile.API_BASE + "/oauth/token", tokenParams, null);
                if (oauth.has("access_token")) {
                    accessToken = getStr(oauth, "access_token", "");
                    if (userId.isEmpty()) userId = getStr(oauth, "user_id", "");
                    if (trustedHash.isEmpty()) trustedHash = getStr(oauth, "trusted_hash", "");
                    expiresAt = parseExpiresAt(oauth);
                } else {
                    return new QrPollResult.Error("Ошибка обмена super_app_token: " + extractError(oauth));
                }
            }
        }

        if (accessToken.isEmpty()) {
            return new QrPollResult.Error("VK не выдал access_token после подтверждения QR");
        }

        String secret = exchangeTokenForSecret(accessToken, deviceId);
        if (userId.isEmpty()) {
            ValidationResult vr = validateToken(accessToken, secret);
            if (vr.ok() && !vr.userId().isEmpty()) userId = vr.userId();
        }
        return new QrPollResult.Success(new TokenBundle(accessToken, secret, userId, trustedHash, expiresAt));
    }

    /** Получение common_token (secret) через auth.getExchangeToken (VkAuthService::ExchangeTokenForSecret). */
    public static String exchangeTokenForSecret(String accessToken, String deviceId) {
        if (accessToken == null || accessToken.isBlank()) return "";
        try {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("create_common_token", "1");
            params.put("create_tier_tokens", "0");
            params.put("api_id", VkDeviceProfile.CLIENT_ID);
            params.put("device_id", deviceId);
            params.put("v", VkDeviceProfile.API_VERSION_AUTH);

            JsonObject root = postForm(
                VkDeviceProfile.API_BASE + "/method/auth.getExchangeToken",
                params,
                accessToken
            );
            if (root.has("response") && root.get("response").isJsonObject()) {
                JsonObject resp = root.getAsJsonObject("response");
                if (resp.has("users_exchange_tokens") && resp.get("users_exchange_tokens").isJsonArray()) {
                    JsonArray tokens = resp.getAsJsonArray("users_exchange_tokens");
                    if (!tokens.isEmpty() && tokens.get(0).isJsonObject()) {
                        return getStr(tokens.get(0).getAsJsonObject(), "common_token", "");
                    }
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    /** Автопродление access_token через exchange_tokens (VkAuthService::RefreshToken). */
    public static RefreshResult refreshToken(String secret) {
        if (secret == null || secret.isBlank()) {
            return new RefreshResult(false, "", 0L, "Secret is empty");
        }
        try {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("client_id", VkDeviceProfile.CLIENT_ID);
            params.put("client_secret", VkDeviceProfile.CLIENT_SECRET);
            params.put("exchange_tokens", secret);
            params.put("active_index", "0");
            params.put("scope", "all");
            params.put("initiator", "expired_token");
            params.put("api_id", VkDeviceProfile.CLIENT_ID);
            params.put("v", VkDeviceProfile.API_VERSION_AUTH);

            JsonObject root = postForm(
                VkDeviceProfile.API_BASE + "/method/auth.refreshTokens",
                params,
                null
            );
            if (root.has("response") && root.get("response").isJsonObject()) {
                JsonObject resp = root.getAsJsonObject("response");
                if (resp.has("success") && resp.get("success").isJsonArray()) {
                    JsonArray arr = resp.getAsJsonArray("success");
                    if (!arr.isEmpty() && arr.get(0).isJsonObject()) {
                        JsonObject item = arr.get(0).getAsJsonObject();
                        if (item.has("access_token") && item.get("access_token").isJsonObject()) {
                            JsonObject tokObj = item.getAsJsonObject("access_token");
                            String newToken = getStr(tokObj, "token", "");
                            long expiresAt = parseExpiresAt(tokObj);
                            if (!newToken.isEmpty()) {
                                return new RefreshResult(true, newToken, expiresAt, "");
                            }
                        }
                    }
                }
            }
            return new RefreshResult(false, "", 0L, extractError(root));
        } catch (Exception e) {
            return new RefreshResult(false, "", 0L, e.getMessage());
        }
    }

    /** Проверка токена через users.get (VkClient::ValidateToken). */
    public static ValidationResult validateToken(String accessToken, String secret) {
        if (accessToken == null || accessToken.isBlank()) {
            return new ValidationResult(false, "", "Пустой токен VK");
        }
        try {
            var ordered = java.util.List.of(
                Map.entry("access_token", accessToken),
                Map.entry("v", VkDeviceProfile.API_VERSION_AUDIO),
                Map.entry("fields", "deactivated"),
                Map.entry("lang", "ru"),
                Map.entry("https", "1")
            );
            String sig = VkDeviceProfile.calculateSig("users.get", ordered, secret);
            Map<String, String> params = new LinkedHashMap<>();
            for (var e : ordered) params.put(e.getKey(), e.getValue());
            if (!sig.isEmpty()) params.put("sig", sig);

            HttpRequest req = HttpRequest.newBuilder(URI.create(VkDeviceProfile.API_BASE + "/method/users.get"))
                .timeout(Duration.ofSeconds(12))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", VkDeviceProfile.UA_AUDIO)
                .header("x-vk-android-client", "new")
                .header("x-screen", "nowhere")
                .POST(HttpRequest.BodyPublishers.ofString(encodeForm(params)))
                .build();
            String body = HTTP.send(req, HttpResponse.BodyHandlers.ofString()).body();
            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            if (root.has("error")) {
                return new ValidationResult(false, "", extractError(root));
            }
            if (root.has("response") && root.get("response").isJsonArray()) {
                JsonArray users = root.getAsJsonArray("response");
                if (!users.isEmpty() && users.get(0).isJsonObject()) {
                    JsonObject u = users.get(0).getAsJsonObject();
                    if (u.has("deactivated")) {
                        return new ValidationResult(false, "", "Аккаунт заморожен: " + getStr(u, "deactivated", ""));
                    }
                    return new ValidationResult(true, getStr(u, "id", ""), "");
                }
            }
            return new ValidationResult(true, "", "");
        } catch (Exception e) {
            return new ValidationResult(false, "", "Сеть: " + e.getMessage());
        }
    }

    private static JsonObject postForm(String url, Map<String, String> params, String bearerToken) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("User-Agent", VkDeviceProfile.UA_AUTH)
            .header("x-vk-android-client", "new")
            .header("x-screen", "nowhere")
            .POST(HttpRequest.BodyPublishers.ofString(encodeForm(params)));
        if (bearerToken != null && !bearerToken.isBlank()) {
            b.header("Authorization", "Bearer " + bearerToken);
        }
        HttpResponse<String> resp = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        return JsonParser.parseString(resp.body()).getAsJsonObject();
    }

    static String encodeForm(Map<String, String> params) {
        return params.entrySet().stream()
            .map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
            .collect(Collectors.joining("&"))
            .replace("+", "%20");
    }

    private static long parseExpiresAt(JsonObject obj) {
        long now = Instant.now().getEpochSecond();
        if (obj.has("expires_at") && !obj.get("expires_at").isJsonNull()) {
            try {
                long v = obj.get("expires_at").getAsLong();
                if (v > now) return v;
            } catch (Exception ignored) {}
        }
        if (obj.has("expires_in") && !obj.get("expires_in").isJsonNull()) {
            try {
                long in = obj.get("expires_in").getAsLong();
                if (in > 0L) return now + in;
            } catch (Exception ignored) {}
        }
        return 0L;
    }

    private static String extractError(JsonObject root) {
        if (root.has("error")) {
            JsonElement e = root.get("error");
            if (e.isJsonObject()) {
                JsonObject eo = e.getAsJsonObject();
                int code = getInt(eo, "error_code", 0);
                String msg = getStr(eo, "error_msg", "unknown");
                return (code > 0 ? "[" + code + "] " : "") + msg;
            }
            String desc = getStr(root, "error_description", "");
            return desc.isEmpty() ? e.getAsString() : desc;
        }
        return "Неизвестный ответ сервера VK";
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    private static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return s;
        }
    }

    private static String getStr(JsonObject obj, String key, String def) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : def;
    }

    private static int getInt(JsonObject obj, String key, int def) {
        try {
            return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsInt() : def;
        } catch (Exception e) {
            return def;
        }
    }
}
