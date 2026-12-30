// src/main/java/com/customdiscs/services/VkAuthClient.java
package com.customdiscs.services;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
 * 1) Нативный вход логин + пароль + 2FA + капча (точный порт VkAuthService.cpp, client_id = 2274003)
 * 2) QR-код с Android client_id = 2274003 (get_anonym_token -> auth.getAuthCode -> auth.checkAuthCode)
 * 3) Вставка URL/токена с vkhost.github.io (vk.com, client_id = 6287487)
 * 4) Обмен токена на common_token (secret) через auth.getExchangeToken и
 *    автопродление через auth.refreshTokens (логика VkAuthService.cpp).
 */
public final class VkAuthClient {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(12))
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

    public sealed interface LoginResult {
        record PasswordRequired(String sid) implements LoginResult {}
        record CodeRequired(String verificationMethod, String sid, String phoneMask) implements LoginResult {}
        record CaptchaRequired(String redirectUri, String captchaImg, String captchaSid) implements LoginResult {}
        record Success(TokenBundle bundle) implements LoginResult {}
        record Error(String message) implements LoginResult {}
    }

    /** Состояние многошагового входа VK (зеркало полей VkAuthService.h). */
    public static final class LoginSession {
        public final String deviceId;
        public String trustedHash;
        public String login = "";
        public String savedPassword = "";
        public String savedCode = "";
        public String anonymToken = "";
        public long anonymTokenExpiry = 0L;
        public String sid = "";
        public String validationSid = "";
        public String flowName = "";
        public String verificationMethod = "";
        public boolean needPassword = false;
        public boolean preferPasswordless = false;
        public boolean captchaFromTokenStep = false;
        public String lastCaptchaSid = "";
        public String lastCaptchaKey = "";
        public String lastSuccessToken = "";

        public LoginSession(String deviceId, String trustedHash) {
            this.deviceId = deviceId == null ? "" : deviceId;
            this.trustedHash = trustedHash == null ? "" : trustedHash;
        }
    }

    public record RefreshResult(boolean ok, String accessToken, long expiresAt, String error) {}

    public record ValidationResult(boolean ok, String userId, String error) {}

    public static String normalizeLogin(String rawLogin) {
        if (rawLogin == null) return "";
        String login = rawLogin.trim();
        if (login.startsWith("+") || (!login.isEmpty() && Character.isDigit(login.charAt(0)))) {
            login = login.replace(" ", "")
                .replace("-", "")
                .replace("(", "")
                .replace(")", "");
        }
        return login;
    }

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

    // ==================== Нативный вход логин + пароль + 2FA + капча (VkAuthService.cpp) ====================

    public static LoginResult startLogin(LoginSession s, String rawLogin, String password) {
        s.login = normalizeLogin(rawLogin);
        if (s.login.isEmpty()) return new LoginResult.Error("Введите телефон или email VK");
        s.savedPassword = password == null ? "" : password;
        s.savedCode = "";
        s.sid = "";
        s.validationSid = "";
        s.flowName = "";
        s.verificationMethod = "";
        s.needPassword = false;
        s.preferPasswordless = false;
        s.captchaFromTokenStep = false;
        s.lastCaptchaSid = "";
        s.lastCaptchaKey = "";
        s.lastSuccessToken = "";

        try {
            ensureAnonymToken(s);
            return validateAccount(s);
        } catch (Exception e) {
            return new LoginResult.Error("Ошибка получения анонимного токена: " + safeMsg(e));
        }
    }

    public static LoginResult submitPassword(LoginSession s, String password) {
        s.savedPassword = password == null ? "" : password;
        if (!s.verificationMethod.isEmpty() && !"password".equals(s.verificationMethod) && s.savedCode.isEmpty()) {
            return new LoginResult.CodeRequired(s.verificationMethod, s.sid, "");
        }
        return requestToken(s);
    }

    public static LoginResult submitCode(LoginSession s, String code) {
        s.savedCode = code == null ? "" : code.trim();
        if (s.needPassword && s.savedPassword.isEmpty()) {
            return new LoginResult.PasswordRequired(s.sid);
        }
        return requestToken(s);
    }

    public static LoginResult submitCaptcha(LoginSession s, String captchaKey) {
        s.lastCaptchaKey = captchaKey == null ? "" : captchaKey.trim();
        if (s.captchaFromTokenStep) {
            return requestToken(s);
        }
        try {
            return validateAccount(s);
        } catch (Exception e) {
            return new LoginResult.Error("Ошибка сети при повторной проверке аккаунта: " + safeMsg(e));
        }
    }

    private static void ensureAnonymToken(LoginSession s) throws Exception {
        long now = Instant.now().getEpochSecond();
        if (!s.anonymToken.isEmpty() && now < s.anonymTokenExpiry - 300) {
            return;
        }
        String[] arr = fetchAnonymTokenWithExpiry(s.deviceId);
        s.anonymToken = arr[0];
        try {
            s.anonymTokenExpiry = Long.parseLong(arr[1]);
        } catch (NumberFormatException ignored) {
            s.anonymTokenExpiry = now + 3600L;
        }
    }

    private static LoginResult validateAccount(LoginSession s) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("login", s.login);
        params.put("force_password", "0");
        params.put("passkey_supported", "0");
        params.put("supported_ways", "callreset,codegen,email,reserve_code,password,push,sms");
        params.put("flow_type", "auth_without_password");
        params.put("sak_version", "1.112");
        params.put("api_id", VkDeviceProfile.CLIENT_ID);
        if (s.trustedHash != null && !s.trustedHash.isEmpty()) {
            params.put("accounts_trusted_hashes", s.trustedHash);
        }
        params.put("device_id", s.deviceId);
        params.put("v", VkDeviceProfile.API_VERSION_AUTH);
        params.put("lang", "ru");
        params.put("https", "1");
        if (!s.lastCaptchaSid.isEmpty() && !s.lastCaptchaKey.isEmpty()) {
            params.put("captcha_sid", s.lastCaptchaSid);
            params.put("captcha_key", s.lastCaptchaKey);
        }
        if (!s.lastSuccessToken.isEmpty()) {
            params.put("success_token", s.lastSuccessToken);
        }

        JsonObject root = postForm(VkDeviceProfile.API_BASE + "/method/auth.validateAccount", params, s.anonymToken);
        if (root.has("error") && root.get("error").isJsonObject()) {
            JsonObject err = root.getAsJsonObject("error");
            int errCode = getInt(err, "error_code", 0);
            String errMsg = getStr(err, "error_msg", "");
            if (errCode == 14 || errMsg.contains("Captcha")) {
                s.captchaFromTokenStep = false;
                s.lastCaptchaSid = getIdStr(err, "captcha_sid");
                return new LoginResult.CaptchaRequired(
                    getStr(err, "redirect_uri", ""),
                    getStr(err, "captcha_img", ""),
                    s.lastCaptchaSid
                );
            }
            return new LoginResult.Error("Ошибка проверки аккаунта: " + extractError(root));
        }

        JsonObject resp = root.has("response") && root.get("response").isJsonObject()
            ? root.getAsJsonObject("response") : new JsonObject();
        s.sid = getStr(resp, "sid", "");
        s.flowName = getStr(resp, "flow_name", "");

        if (s.sid.isEmpty() && "need_registration".equals(s.flowName)) {
            return new LoginResult.Error("Аккаунт с таким логином не найден в VK");
        }

        JsonObject nextStep = resp.has("next_step") && resp.get("next_step").isJsonObject()
            ? resp.getAsJsonObject("next_step") : new JsonObject();
        s.verificationMethod = getStr(nextStep, "verification_method", "");
        s.needPassword = getBool(nextStep, "need_password", false);
        String phoneMask = getStr(resp, "phone_mask", "");

        LOGGER.info("VkAuth: validateAccount ok flow={}, method={}, need_password={}",
            s.flowName, s.verificationMethod, s.needPassword);

        // В соответствии с нативным Android-клиентом VK (VK_ANDROID_AUTH_FLOW.md §4):
        // ориентируемся ТОЛЬКО на verification_method == "password" и флаг next_step.need_password,
        // НЕ проверяя flow_name.contains("password") (т.к. VK отдаёт flow_name="need_password_and_validation"
        // при need_password=false, разрешая беспарольный вход по 2FA/Push/SMS без лимита паролей).
        boolean passwordRequired = shouldRequirePassword(s.verificationMethod, s.needPassword);

        // Case 1: Беспарольный вход (2FA codegen / push / sms / callreset / email без пароля)
        if (!passwordRequired && !s.verificationMethod.isEmpty()) {
            s.preferPasswordless = true;
            if (s.savedCode.isEmpty()) {
                return new LoginResult.CodeRequired(s.verificationMethod, s.sid, phoneMask);
            }
            return requestToken(s);
        }

        // Case 2: Сервер явно требует пароль
        s.preferPasswordless = false;
        if (s.savedPassword.isEmpty()) {
            return new LoginResult.PasswordRequired(s.sid);
        }
        if (!s.verificationMethod.isEmpty() && !"password".equals(s.verificationMethod) && s.savedCode.isEmpty()) {
            return new LoginResult.CodeRequired(s.verificationMethod, s.sid, phoneMask);
        }
        return requestToken(s);
    }

    static boolean shouldRequirePassword(String verificationMethod, boolean needPassword) {
        return "password".equals(verificationMethod) || needPassword;
    }

    static String selectGrantType(String verificationMethod, boolean preferPasswordless, String savedPassword) {
        if (!preferPasswordless && savedPassword != null && !savedPassword.isEmpty()) {
            return "password";
        }
        if ("sms".equals(verificationMethod) || "callreset".equals(verificationMethod)) {
            return "phone_confirmation_sid";
        }
        return "without_password";
    }

    private static LoginResult requestToken(LoginSession s) {
        return requestTokenInternal(s, true);
    }

    private static LoginResult requestTokenInternal(LoginSession s, boolean allowFallback) {
        try {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("scope", "all");
            params.put("client_id", VkDeviceProfile.CLIENT_ID);
            params.put("client_secret", VkDeviceProfile.CLIENT_SECRET);
            params.put("username", s.login);
            params.put("2fa_supported", "1");
            params.put("libverify_support", "1");
            params.put("device_trusted_hash_support", "1");
            params.put("supported_ways", "push,email");
            params.put("flow_type", "tg_flow");
            params.put("sak_version", "1.142");
            params.put("v", VkDeviceProfile.API_VERSION_AUTH);
            params.put("https", "1");
            params.put("api_id", VkDeviceProfile.CLIENT_ID);
            params.put("lang", "ru");
            params.put("device_id", s.deviceId);
            params.put("anonymous_token", s.anonymToken);
            if (s.trustedHash != null && !s.trustedHash.isEmpty()) {
                params.put("device_trusted_hash", s.trustedHash);
            }

            String sidToUse = !s.validationSid.isEmpty() ? s.validationSid : s.sid;
            if (!sidToUse.isEmpty()) {
                params.put("sid", sidToUse);
            }

            String grantType = selectGrantType(s.verificationMethod, s.preferPasswordless, s.savedPassword);
            params.put("grant_type", grantType);
            if ("password".equals(grantType)) {
                params.put("password", s.savedPassword);
            } else if ("without_password".equals(grantType)) {
                params.put("password", "");
            }
            if (!s.savedCode.isEmpty()) {
                params.put("code", s.savedCode);
            }

            if (!s.lastCaptchaSid.isEmpty() && !s.lastCaptchaKey.isEmpty()) {
                params.put("captcha_sid", s.lastCaptchaSid);
                params.put("captcha_key", s.lastCaptchaKey);
            }
            if (!s.lastSuccessToken.isEmpty()) {
                params.put("success_token", s.lastSuccessToken);
            }

            JsonObject root = postForm(VkDeviceProfile.API_BASE + "/oauth/token", params, null);
            if (root.has("error")) {
                String errStr = root.get("error").isJsonPrimitive() ? root.get("error").getAsString() : "";
                int errCode = getInt(root, "error_code", 0);

                if ("need_captcha".equals(errStr) || errCode == 14) {
                    s.captchaFromTokenStep = true;
                    s.lastCaptchaSid = getIdStr(root, "captcha_sid");
                    return new LoginResult.CaptchaRequired(
                        getStr(root, "redirect_uri", ""),
                        getStr(root, "captcha_img", ""),
                        s.lastCaptchaSid
                    );
                }

                if ("need_validation".equals(errStr) || "need_authcheck".equals(errStr)) {
                    s.validationSid = getStr(root, "validation_sid", "");
                    if (s.validationSid.isEmpty()) s.validationSid = getStr(root, "sid", "");
                    String valType = getStr(root, "validation_type", "2fa");
                    if (valType.isEmpty()) valType = "2fa";
                    s.verificationMethod = valType;
                    s.savedCode = "";
                    String mask = getStr(root, "phone_mask", "");
                    LOGGER.info("VkAuth: 2FA required ({})", valType);
                    return new LoginResult.CodeRequired(valType, s.validationSid, mask);
                }

                String desc = getStr(root, "error_description", "");
                if (desc.isEmpty() && root.has("ban_info") && root.get("ban_info").isJsonObject()) {
                    desc = getStr(root.getAsJsonObject("ban_info"), "message", "");
                }
                if (desc.isEmpty()) desc = extractError(root);
                String lowerDesc = desc.toLowerCase(java.util.Locale.ROOT);

                // Если without_password вернул запрос пароля — переключаемся на пароль
                if (!"password".equals(grantType) && ("need_password".equals(errStr)
                    || lowerDesc.contains("need_password") || lowerDesc.contains("введите пароль"))) {
                    s.preferPasswordless = false;
                    s.needPassword = true;
                    if (allowFallback && !s.savedPassword.isEmpty()) {
                        return requestTokenInternal(s, false);
                    }
                    return new LoginResult.PasswordRequired(sidToUse);
                }

                // Если вход по паролю заблокирован лимитом попыток, но уже есть 2FA-код — пробуем without_password
                if ("password".equals(grantType) && allowFallback && !s.savedCode.isEmpty()
                    && (lowerDesc.contains("слишком много попыток") || lowerDesc.contains("too many"))) {
                    LOGGER.info("VkAuth: password grant rate-limited, retrying without_password with 2FA code");
                    s.preferPasswordless = true;
                    return requestTokenInternal(s, false);
                }

                s.savedCode = "";
                if ("password".equals(grantType)) {
                    s.savedPassword = "";
                }
                LOGGER.warn("VkAuth: /oauth/token error (grant={}): {}", grantType, desc);
                return new LoginResult.Error("Ошибка авторизации: " + desc);
            }

            s.savedPassword = "";
            s.savedCode = "";

            if (root.has("access_token")) {
                String token = getStr(root, "access_token", "");
                String userId = getStr(root, "user_id", "");
                String trustedHash = getStr(root, "trusted_hash", s.trustedHash);
                long expiresAt = parseExpiresAt(root);
                if (!trustedHash.isEmpty()) s.trustedHash = trustedHash;
                String secret = exchangeTokenForSecret(token, s.deviceId);
                return new LoginResult.Success(new TokenBundle(token, secret, userId, trustedHash, expiresAt));
            }
            return new LoginResult.Error("Неизвестный ответ авторизации VK (ключи: " + root.keySet() + ")");
        } catch (Exception e) {
            return new LoginResult.Error("Ошибка сети при авторизации: " + safeMsg(e));
        }
    }

    // ==================== QR-авторизация (Android client_id = 2274003) ====================

    public static String fetchAnonymToken(String deviceId) throws Exception {
        return fetchAnonymTokenWithExpiry(deviceId)[0];
    }

    private static String[] fetchAnonymTokenWithExpiry(String deviceId) throws Exception {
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
            String exp = root.has("expired_at") && !root.get("expired_at").isJsonNull()
                ? root.get("expired_at").getAsString() : "0";
            return new String[]{root.get("token").getAsString(), exp};
        }
        String err = extractError(root);
        throw new IllegalStateException("Не удалось получить анонимный токен VK: " + err);
    }

    public static QrSession startQrAuth(String deviceId) throws Exception {
        String anonymToken = fetchAnonymToken(deviceId);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("device_name", "CustomDiscs Minecraft");
        params.put("client_id", VkDeviceProfile.CLIENT_ID);
        params.put("api_id", VkDeviceProfile.CLIENT_ID);
        params.put("device_id", deviceId);
        params.put("force_regenerate", "1");
        params.put("auth_code_flow", "0");
        params.put("access_token", anonymToken);
        params.put("anonymous_token", anonymToken);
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
            throw new IllegalStateException("VK не вернул данные QR-кода: " + root.keySet());
        }
        return new QrSession(authHash, authUrl, authCode, anonymToken, expiresIn);
    }

    public static QrPollResult pollQrAuth(QrSession session, String deviceId) {
        try {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("auth_hash", session.authHash());
            params.put("client_id", VkDeviceProfile.CLIENT_ID);
            params.put("api_id", VkDeviceProfile.CLIENT_ID);
            params.put("device_id", deviceId);
            params.put("v", VkDeviceProfile.API_VERSION_AUTH);
            params.put("lang", "ru");
            params.put("https", "1");
            params.put("access_token", session.anonymToken());
            params.put("anonymous_token", session.anonymToken());

            JsonObject root = postForm(
                VkDeviceProfile.API_BASE + "/method/auth.checkAuthCode",
                params,
                session.anonymToken()
            );
            if (root.has("error")) {
                String err = extractError(root);
                LOGGER.warn("VkAuth QR: checkAuthCode error={}", err);
                return new QrPollResult.Error(err);
            }
            JsonObject resp = root.has("response") && root.get("response").isJsonObject()
                ? root.getAsJsonObject("response") : new JsonObject();
            int status = getInt(resp, "status", 0);
            if (status >= 2) {
                LOGGER.info("VkAuth QR: status={}, response keys={}", status, resp.keySet());
            }

            return switch (status) {
                case 0 -> new QrPollResult.Pending();
                case 1 -> new QrPollResult.Scanned();
                case 2 -> completeQrAuth(session, resp, deviceId);
                case 3 -> new QrPollResult.Expired("Вход по QR отменён");
                case 4 -> new QrPollResult.Expired("QR-код истёк, сгенерируйте новый");
                default -> new QrPollResult.Pending();
            };
        } catch (Exception e) {
            LOGGER.warn("VkAuth QR poll failed: {}", e.getMessage());
            return new QrPollResult.Error("Сеть: " + safeMsg(e));
        }
    }

    private static QrPollResult completeQrAuth(QrSession session, JsonObject resp, String deviceId) throws Exception {
        String accessToken = getStr(resp, "access_token", "");
        String userId = getStr(resp, "user_id", "");
        String trustedHash = getStr(resp, "trusted_hash", "");
        long expiresAt = parseExpiresAt(resp);

        if (accessToken.isEmpty() && resp.has("super_app_token")) {
            String superAppToken = getStr(resp, "super_app_token", "");
            if (!superAppToken.isEmpty()) {
                JsonObject oauth = exchangeSuperAppToken(superAppToken, session.anonymToken(), deviceId);
                if (oauth.has("access_token")) {
                    accessToken = getStr(oauth, "access_token", "");
                    if (userId.isEmpty()) userId = getStr(oauth, "user_id", "");
                    if (trustedHash.isEmpty()) trustedHash = getStr(oauth, "trusted_hash", "");
                    expiresAt = parseExpiresAt(oauth);
                } else {
                    String err = extractError(oauth);
                    LOGGER.warn("VkAuth QR: super_app_token exchange failed: {} (keys={})", err, oauth.keySet());
                    return new QrPollResult.Error(
                        "Ошибка обмена QR-токена: " + err + " — попробуйте вход по логину/паролю или VKHost"
                    );
                }
            }
        }

        if (accessToken.isEmpty()) {
            LOGGER.warn("VkAuth QR: missing access_token after approval, keys={}", resp.keySet());
            return new QrPollResult.Error(
                "VK не выдал access_token (ключи: " + resp.keySet() + ") — используйте логин/пароль или VKHost"
            );
        }

        String secret = exchangeTokenForSecret(accessToken, deviceId);
        if (userId.isEmpty()) {
            ValidationResult vr = validateToken(accessToken, secret);
            if (vr.ok() && !vr.userId().isEmpty()) userId = vr.userId();
        }
        return new QrPollResult.Success(new TokenBundle(accessToken, secret, userId, trustedHash, expiresAt));
    }

    private static JsonObject exchangeSuperAppToken(String superAppToken, String anonymToken, String deviceId) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("grant_type", "super_app_token");
        params.put("super_app_token", superAppToken);
        params.put("client_id", VkDeviceProfile.CLIENT_ID);
        params.put("client_secret", VkDeviceProfile.CLIENT_SECRET);
        params.put("anonymous_token", anonymToken);
        params.put("scope", "all");
        params.put("device_id", deviceId);
        params.put("v", VkDeviceProfile.API_VERSION_AUTH);
        params.put("lang", "ru");
        params.put("https", "1");

        JsonObject first = postForm(VkDeviceProfile.API_BASE + "/oauth/token", params, null);
        if (first.has("access_token")) return first;

        // Повтор без scope/anonymous_token на случай internal error со стороны VK OAuth
        Map<String, String> retry = new LinkedHashMap<>();
        retry.put("grant_type", "super_app_token");
        retry.put("super_app_token", superAppToken);
        retry.put("client_id", VkDeviceProfile.CLIENT_ID);
        retry.put("client_secret", VkDeviceProfile.CLIENT_SECRET);
        retry.put("device_id", deviceId);
        retry.put("v", VkDeviceProfile.API_VERSION_AUTH);
        retry.put("lang", "ru");
        retry.put("https", "1");
        JsonObject second = postForm(VkDeviceProfile.API_BASE + "/oauth/token", retry, null);
        if (second.has("access_token")) return second;
        return first.has("error") ? first : second;
    }

    // ==================== Exchange / Refresh / Validate ====================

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

    public static ValidationResult validateToken(String accessToken, String secret) {
        if (accessToken == null || accessToken.isBlank()) {
            return new ValidationResult(false, "", "Пустой токен VK");
        }
        try {
            boolean hasSecret = secret != null && !secret.isBlank();
            String apiVer = hasSecret ? VkDeviceProfile.API_VERSION_AUDIO : VkDeviceProfile.API_VERSION_KATE_FALLBACK;
            var ordered = java.util.List.of(
                Map.entry("access_token", accessToken),
                Map.entry("v", apiVer),
                Map.entry("fields", "deactivated"),
                Map.entry("lang", "ru"),
                Map.entry("https", "1")
            );
            String sig = hasSecret ? VkDeviceProfile.calculateSig("users.get", ordered, secret) : "";
            Map<String, String> params = new LinkedHashMap<>();
            for (var e : ordered) params.put(e.getKey(), e.getValue());
            if (!sig.isEmpty()) params.put("sig", sig);

            HttpRequest.Builder reqB = HttpRequest.newBuilder(URI.create(VkDeviceProfile.API_BASE + "/method/users.get"))
                .timeout(Duration.ofSeconds(12))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", hasSecret ? VkDeviceProfile.UA_AUDIO : VkDeviceProfile.UA_KATE);
            if (hasSecret) {
                reqB.header("x-vk-android-client", "new").header("x-screen", "nowhere");
            }
            HttpRequest req = reqB.POST(HttpRequest.BodyPublishers.ofString(encodeForm(params))).build();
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

    private static String getIdStr(JsonObject obj, String key) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) return "";
        try {
            if (obj.get(key).getAsJsonPrimitive().isNumber()) {
                return String.valueOf(obj.get(key).getAsLong());
            }
            return obj.get(key).getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static int getInt(JsonObject obj, String key, int def) {
        try {
            return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsInt() : def;
        } catch (Exception e) {
            return def;
        }
    }

    private static boolean getBool(JsonObject obj, String key, boolean def) {
        try {
            return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsBoolean() : def;
        } catch (Exception e) {
            return def;
        }
    }

    private static String safeMsg(Throwable t) {
        String m = t.getMessage();
        return (m == null || m.isBlank()) ? t.getClass().getSimpleName() : m;
    }
}
