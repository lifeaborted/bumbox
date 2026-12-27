package com.customdiscs.services;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Авторизация Яндекс Музыки без невалидного redirect_uri (как в OAuthManager.cpp + AndroidPlayerBridge.cpp).
 * Клиентский ID 23cabbbdc6cd418abb4b39c32c41195d использует свой стандартный callback (music.yandex.ru / oauth.yandex.ru).
 */
public final class YandexAuthHelper {
    public static final String CLIENT_ID = "23cabbbdc6cd418abb4b39c32c41195d";
    public static final String AUTHORIZE_URL =
        "https://oauth.yandex.ru/authorize?response_type=token&client_id=" + CLIENT_ID;
    public static final String USER_AGENT = "Yandex-Music-API";

    private static final Pattern TOKEN_RE = Pattern.compile("(?:^|[#?&])access_token=([^&#\\s]+)");
    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();

    public record ValidationResult(boolean ok, String userId, String login, String error) {}

    private YandexAuthHelper() {}

    /** Извлекает OAuth access_token из redirect URL (как OAuthManager::onUrlIntercepted) или принимает сырой токен. */
    public static String parseTokenInput(String rawInput) {
        if (rawInput == null) return "";
        String input = rawInput.trim();
        if (input.isEmpty()) return "";
        Matcher m = TOKEN_RE.matcher(input);
        if (m.find()) {
            try {
                return URLDecoder.decode(m.group(1), StandardCharsets.UTF_8).trim();
            } catch (Exception e) {
                return m.group(1).trim();
            }
        }
        if (!input.contains("://") && !input.contains(" ") && input.length() >= 16) {
            return input;
        }
        return "";
    }

    /** Проверяет токен через /account/status и возвращает UID (как YandexClient::EnsureUserId). */
    public static ValidationResult validateToken(String token) {
        if (token == null || token.isBlank()) {
            return new ValidationResult(false, "", "", "Пустой токен Яндекс Музыки");
        }
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.music.yandex.net/account/status"))
                .timeout(Duration.ofSeconds(12))
                .header("Authorization", "OAuth " + token.trim())
                .header("User-Agent", USER_AGENT)
                .GET().build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                return new ValidationResult(false, "", "", "HTTP " + resp.statusCode() + " (проверь токен)");
            }
            JsonObject root = JsonParser.parseString(resp.body()).getAsJsonObject();
            JsonObject result = root.has("result") && root.get("result").isJsonObject()
                ? root.getAsJsonObject("result") : null;
            JsonObject account = result != null && result.has("account") && result.get("account").isJsonObject()
                ? result.getAsJsonObject("account") : null;
            if (account == null) {
                return new ValidationResult(false, "", "", "Не удалось прочитать профиль Яндекса");
            }
            String uid = "";
            if (account.has("uid") && !account.get("uid").isJsonNull()) {
                JsonElement uv = account.get("uid");
                uid = uv.isJsonPrimitive() ? (uv.getAsJsonPrimitive().isNumber()
                    ? String.valueOf(uv.getAsLong()) : uv.getAsString()) : "";
            }
            String login = account.has("login") && !account.get("login").isJsonNull()
                ? account.get("login").getAsString() : "";
            return new ValidationResult(true, uid, login, "");
        } catch (Exception e) {
            return new ValidationResult(false, "", "", "Сеть: " + e.getMessage());
        }
    }
}
