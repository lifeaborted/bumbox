// src/main/java/com/customdiscs/services/VkAuthClient.java
package com.customdiscs.services;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Авторизация и автопродление токена VK:
 * 1) Нативный вход VK Android (client_id = 2274003) с полной поддержкой современного пайплайна
 *    auth.validateAccount -> ecosystem.sendOtp* -> ecosystem.checkOtp -> /oauth/token ->
 *    auth.getExchangeToken (common_token / secret) -> auth.refreshTokens:
 *    - вход по Push-коду в приложение VK БЕЗ пароля (обходит лимит попыток пароля);
 *    - вход с паролем + Google Authenticator (codegen) / SMS / капчей.
 * 2) Вход по официальному QR + 6-значному коду через WebView2 (AuthHelper.exe) с сохранением
 *    долгоживущих сессионных cookies и автоматическим фоновым продлением токена.
 */
public final class VkAuthClient {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(12))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();

    private static final Pattern TOKEN_PARAM = Pattern.compile("(?:^|[#?&])access_token=([A-Za-z0-9._-]+)");
    private static final Pattern EXPIRES_PARAM = Pattern.compile("(?:^|[#?&])expires_in=(\\d+)");
    private static final Pattern USER_ID_PARAM = Pattern.compile("(?:^|[#?&])user_id=(\\d+)");
    private static final Pattern SECRET_PARAM = Pattern.compile("(?:^|[#?&])secret=([^&#\\s]+)");
    private static final Pattern WINDOW_INIT_RE = Pattern.compile("window\\.init\\s*=\\s*(\\{.*?\\});", Pattern.DOTALL);

    public record ParsedVkHost(String accessToken, String secret, String userId, long expiresAt) {}

    public record WebViewVkOutput(ParsedVkHost parsed, String webCookiesJson) {}

    public record TokenBundle(String accessToken, String secret, String userId, String trustedHash, long expiresAt) {}

    public sealed interface LoginResult {
        record PasswordRequired(String sid) implements LoginResult {}
        record CodeRequired(String verificationMethod, String sid, String phoneMask) implements LoginResult {}
        record CaptchaRequired(String redirectUri, String captchaImg, String captchaSid) implements LoginResult {}
        record Success(TokenBundle bundle) implements LoginResult {}
        record Error(String message) implements LoginResult {}
    }

    /** Состояние многошагового входа VK Android (2274003). */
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
        public boolean preferPush = false;
        public boolean preferPasswordless = false;
        public boolean otpVerified = false;
        public boolean canSkipPassword = false;
        public boolean captchaFromTokenStep = false;
        public String lastCaptchaSid = "";
        public String lastCaptchaKey = "";
        public String lastSuccessToken = "";
        public final Set<String> availableMethods = new LinkedHashSet<>();

        public LoginSession(String deviceId, String trustedHash) {
            this.deviceId = deviceId == null ? "" : deviceId;
            this.trustedHash = trustedHash == null ? "" : trustedHash;
        }
    }

    public record RefreshResult(boolean ok, String accessToken, long expiresAt, String error) {}

    public record WebRefreshResult(boolean ok, String accessToken, long expiresAt, String updatedCookiesJson, String error) {}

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

    /** Проверяет, что URL является финальным OAuth-редиректом blank.html#access_token=... (а не промежуточным шагом id.vk). */
    public static boolean isFinalVkOAuthRedirect(String url) {
        if (url == null) return false;
        int hashIdx = url.indexOf('#');
        if (hashIdx < 0) return false;
        String beforeHash = url.substring(0, hashIdx).toLowerCase(Locale.ROOT);
        String fragment = url.substring(hashIdx).toLowerCase(Locale.ROOT);
        return beforeHash.contains("/blank.html") && fragment.contains("access_token=");
    }
    /** Разбирает JSON-ответ AuthHelper.exe ({redirect_url, cookies}) либо обычную redirect-ссылку / токен. */
    public static WebViewVkOutput parseWebViewVkOutput(String rawInput) {
        if (rawInput == null) return null;
        String trimmed = stripBom(rawInput).trim();
        if (trimmed.isEmpty()) return null;

        if (trimmed.startsWith("{")) {
            try {
                JsonObject obj = JsonParser.parseString(trimmed).getAsJsonObject();
                String redirectUrl = getStr(obj, "redirect_url", "");
                ParsedVkHost parsed = parseVkHostInput(redirectUrl);
                if (parsed == null) return null;
                String cookiesJson = "";
                if (obj.has("cookies") && obj.get("cookies").isJsonArray()) {
                    JsonArray arr = obj.getAsJsonArray("cookies");
                    if (!arr.isEmpty()) {
                        cookiesJson = GSON.toJson(arr);
                    }
                }
                return new WebViewVkOutput(parsed, cookiesJson);
            } catch (Exception e) {
                LOGGER.warn("VkAuth: failed to parse WebView JSON output: {}", e.getMessage());
            }
        }

        ParsedVkHost plain = parseVkHostInput(trimmed);
        return plain == null ? null : new WebViewVkOutput(plain, "");
    }

    /** Извлекает access_token (и опционально user_id/expires_in/secret) из redirect-ссылки или сырого токена. */
    public static ParsedVkHost parseVkHostInput(String rawInput) {
        if (rawInput == null) return null;
        String input = stripBom(rawInput).trim().replace("\\u0026", "&");
        if (input.isEmpty()) return null;

        Matcher tm = TOKEN_PARAM.matcher(input);
        String token;
        if (tm.find()) {
            token = urlDecode(tm.group(1)).trim();
        } else if (!input.contains("://") && !input.contains("=") && !input.contains(" ")
            && !input.contains("\"") && !input.contains("{") && input.length() >= 20) {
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

    // ==================== Нативный вход VK Android (2274003) + ecosystem.checkOtp / Push ====================

    public static LoginResult startLogin(LoginSession s, String rawLogin, String password) {
        return startLogin(s, rawLogin, password, "", false);
    }

    public static LoginResult startLogin(LoginSession s, String rawLogin, String password,
                                         String initialCode, boolean preferPush) {
        s.login = normalizeLogin(rawLogin);
        if (s.login.isEmpty()) return new LoginResult.Error("Введите телефон или email VK");
        s.savedPassword = password == null ? "" : password;
        s.savedCode = preferPush ? "" : (initialCode == null ? "" : initialCode.trim());
        s.sid = "";
        s.validationSid = "";
        s.flowName = "";
        s.verificationMethod = "";
        s.needPassword = false;
        s.preferPush = preferPush;
        s.preferPasswordless = false;
        s.otpVerified = false;
        s.canSkipPassword = false;
        s.captchaFromTokenStep = false;
        s.lastCaptchaSid = "";
        s.lastCaptchaKey = "";
        s.lastSuccessToken = "";
        s.availableMethods.clear();

        try {
            ensureAnonymToken(s);
            return validateAccount(s);
        } catch (Exception e) {
            return new LoginResult.Error("Ошибка получения анонимного токена: " + safeMsg(e));
        }
    }

    /**
     * Запрашивает беспарольный одноразовый код (Push -> Email -> SMS -> CallReset)
     * ВСЕГДА на чистом свежем sid из auth.validateAccount (не переиспользуя уже погашенный sid).
     */
    public static LoginResult requestPushCode(LoginSession s, String rawLogin, String password) {
        return startLogin(s, rawLogin, password, "", true);
    }

    public static LoginResult submitPassword(LoginSession s, String password) {
        s.savedPassword = password == null ? "" : password;
        if (!s.otpVerified && !s.verificationMethod.isEmpty() && !"password".equals(s.verificationMethod)) {
            if (s.savedCode.isEmpty()) {
                return new LoginResult.CodeRequired(describeMethod(s.verificationMethod), s.sid, "");
            }
            return verifyOtpAndRequestToken(s, s.savedCode);
        }
        s.preferPasswordless = false;
        return requestToken(s);
    }

    public static LoginResult submitCode(LoginSession s, String code) {
        String trimmed = code == null ? "" : code.trim();
        if (trimmed.isEmpty()) {
            return new LoginResult.Error("Введите 6-значный код подтверждения");
        }
        return verifyOtpAndRequestToken(s, trimmed);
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

    static String sendOtpMethodFor(String verificationMethod) {
        if (verificationMethod == null) return null;
        return switch (verificationMethod) {
            case "push" -> "ecosystem.sendOtpPush";
            case "sms" -> "ecosystem.sendOtpSms";
            case "email" -> "ecosystem.sendOtpEmail";
            case "callreset" -> "ecosystem.sendOtpCallReset";
            default -> null;
        };
    }

    private static String describeMethod(String method) {
        if (method == null || method.isEmpty()) return "2FA";
        return switch (method) {
            case "codegen" -> "Google Authenticator / 2FA";
            case "push" -> "Push в приложении VK";
            case "sms" -> "SMS";
            case "callreset" -> "последние цифры звонка";
            case "email" -> "код из Email";
            case "reserve_code" -> "резервный код";
            default -> method;
        };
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
        params.put("client_id", VkDeviceProfile.CLIENT_ID);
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

        fetchVerificationMethods(s);

        LOGGER.info("VkAuth: validateAccount ok flow={}, method={}, need_password={}, available={}",
            s.flowName, s.verificationMethod, s.needPassword, s.availableMethods);

        // Если пользователь нажал «Код» (альтернативный OTP: Push -> Email -> SMS -> CallReset на свежем sid):
        if (s.preferPush && !s.sid.isEmpty()) {
            for (String candidate : new String[]{"push", "email", "sms", "callreset"}) {
                if (!s.availableMethods.isEmpty() && !s.availableMethods.contains(candidate)) continue;
                if (sendEcosystemOtp(s, candidate, s.sid)) {
                    s.verificationMethod = candidate;
                    s.savedCode = "";
                    return new LoginResult.CodeRequired(describeMethod(candidate), s.sid, phoneMask);
                }
            }
            return new LoginResult.Error("VK не смог отправить одноразовый код (доступно: " + s.availableMethods + ") — войдите через кнопку «QR»");
        }

        // Если следующий шаг — OTP/2FA (codegen, push, sms, email, callreset, reserve_code)
        if (!s.verificationMethod.isEmpty() && !"password".equals(s.verificationMethod)) {
            // Для push/sms/email/callreset нужно явно запросить отправку кода через ecosystem.sendOtp*
            if (sendOtpMethodFor(s.verificationMethod) != null) {
                sendEcosystemOtp(s, s.verificationMethod, s.sid);
            }
            if (!s.savedCode.isEmpty()) {
                return verifyOtpAndRequestToken(s, s.savedCode);
            }
            return new LoginResult.CodeRequired(describeMethod(s.verificationMethod), s.sid, phoneMask);
        }

        // Обычный вход по паролю без предварительного OTP
        s.preferPasswordless = false;
        if (s.savedPassword.isEmpty()) {
            return new LoginResult.PasswordRequired(s.sid);
        }
        return requestToken(s);
    }

    private static void fetchVerificationMethods(LoginSession s) {
        if (s.sid.isEmpty()) return;
        try {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("v", VkDeviceProfile.API_VERSION_AUTH);
            params.put("client_id", VkDeviceProfile.CLIENT_ID);
            params.put("api_id", VkDeviceProfile.CLIENT_ID);
            params.put("sid", s.sid);
            params.put("device_id", s.deviceId);
            params.put("anonymous_token", s.anonymToken);
            params.put("lang", "ru");
            params.put("https", "1");

            JsonObject root = postForm(
                VkDeviceProfile.API_BASE + "/method/ecosystem.getVerificationMethods",
                params, s.anonymToken
            );
            if (root.has("response") && root.get("response").isJsonObject()) {
                JsonObject resp = root.getAsJsonObject("response");
                if (resp.has("methods") && resp.get("methods").isJsonArray()) {
                    for (JsonElement el : resp.getAsJsonArray("methods")) {
                        if (el.isJsonObject()) {
                            String name = getStr(el.getAsJsonObject(), "name", "");
                            if (!name.isEmpty()) s.availableMethods.add(name);
                        }
                    }
                }
            }
        } catch (Exception e) {
            LOGGER.debug("VkAuth: getVerificationMethods skipped: {}", e.getMessage());
        }
    }

    private static boolean sendEcosystemOtp(LoginSession s, String method, String sidToUse) {
        String apiMethod = sendOtpMethodFor(method);
        if (apiMethod == null || sidToUse == null || sidToUse.isEmpty()) return false;
        try {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("v", VkDeviceProfile.API_VERSION_AUTH);
            params.put("client_id", VkDeviceProfile.CLIENT_ID);
            params.put("api_id", VkDeviceProfile.CLIENT_ID);
            params.put("sid", sidToUse);
            params.put("device_id", s.deviceId);
            params.put("anonymous_token", s.anonymToken);
            params.put("lang", "ru");
            params.put("https", "1");

            JsonObject root = postForm(VkDeviceProfile.API_BASE + "/method/" + apiMethod, params, s.anonymToken);
            if (root.has("error")) {
                LOGGER.warn("VkAuth: {} error: {}", apiMethod, extractError(root));
                return false;
            }
            if (root.has("response") && root.get("response").isJsonObject()) {
                JsonObject resp = root.getAsJsonObject("response");
                String updatedSid = getStr(resp, "sid", "");
                if (!updatedSid.isEmpty()) s.sid = updatedSid;
            }
            LOGGER.info("VkAuth: {} sent successfully", apiMethod);
            return true;
        } catch (Exception e) {
            LOGGER.warn("VkAuth: {} exception: {}", apiMethod, e.getMessage());
            return false;
        }
    }

    /**
     * Ключевой шаг современного VK ID (как в vk_api._pass_confirmation_code):
     * подтверждает 6-значный код через ecosystem.checkOtp, получает верифицированный sid
     * и флаг can_skip_password, после чего запрашивает токен VK Android (2274003).
     */
    private static LoginResult verifyOtpAndRequestToken(LoginSession s, String code) {
        s.savedCode = code;
        String activeSid = !s.validationSid.isEmpty() ? s.validationSid : s.sid;

        // Если это старый validation_sid напрямую из /oauth/token need_validation — шлём сразу в /oauth/token
        if (!s.validationSid.isEmpty()) {
            return requestToken(s);
        }

        try {
            ensureAnonymToken(s);
            String method = s.verificationMethod.isEmpty() ? "codegen" : s.verificationMethod;
            Map<String, String> params = new LinkedHashMap<>();
            params.put("v", VkDeviceProfile.API_VERSION_AUTH);
            params.put("client_id", VkDeviceProfile.CLIENT_ID);
            params.put("api_id", VkDeviceProfile.CLIENT_ID);
            params.put("sid", activeSid);
            params.put("device_id", s.deviceId);
            params.put("code", code);
            params.put("verification_method", method);
            params.put("anonymous_token", s.anonymToken);
            params.put("lang", "ru");
            params.put("https", "1");

            JsonObject root = postForm(VkDeviceProfile.API_BASE + "/method/ecosystem.checkOtp", params, s.anonymToken);
            if (root.has("error") && root.get("error").isJsonObject()) {
                JsonObject err = root.getAsJsonObject("error");
                int errCode = getInt(err, "error_code", 0);
                if (errCode == 14) {
                    s.captchaFromTokenStep = false;
                    s.lastCaptchaSid = getIdStr(err, "captcha_sid");
                    return new LoginResult.CaptchaRequired(
                        getStr(err, "redirect_uri", ""),
                        getStr(err, "captcha_img", ""),
                        s.lastCaptchaSid
                    );
                }
                // Фолбэк только если метод не поддерживается данным sid
                if (errCode == 3) {
                    return requestToken(s);
                }
                s.savedCode = "";
                String msg = extractError(root);
                LOGGER.warn("VkAuth: ecosystem.checkOtp rejected (method={}): {}", method, msg);
                return new LoginResult.Error("Код не принят VK: " + msg);
            }

            if (root.has("response") && root.get("response").isJsonObject()) {
                JsonObject resp = root.getAsJsonObject("response");
                String newSid = getStr(resp, "sid", s.sid);
                if (!newSid.isEmpty()) s.sid = newSid;
                s.canSkipPassword = getBool(resp, "can_skip_password", false);
                s.otpVerified = true;
                LOGGER.info("VkAuth: ecosystem.checkOtp ok method={}, can_skip_password={}, keys={}",
                    method, s.canSkipPassword, resp.keySet());

                if (s.canSkipPassword) {
                    s.preferPasswordless = true;
                    return requestToken(s);
                }

                // TOTP (Google Authenticator) подтверждён, но VK требует пароль как первый фактор
                s.preferPasswordless = false;
                if (s.savedPassword.isEmpty()) {
                    return new LoginResult.PasswordRequired(s.sid);
                }
                return requestToken(s);
            }
            return requestToken(s);
        } catch (Exception e) {
            return new LoginResult.Error("Ошибка проверки кода VK: " + safeMsg(e));
        }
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
            if (!s.otpVerified && !s.savedCode.isEmpty()) {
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
                    s.otpVerified = false;
                    s.savedCode = "";
                    String mask = getStr(root, "phone_mask", "");
                    LOGGER.info("VkAuth: 2FA required ({})", valType);
                    return new LoginResult.CodeRequired(describeMethod(valType), s.validationSid, mask);
                }

                String desc = getStr(root, "error_description", "");
                if (desc.isEmpty() && root.has("ban_info") && root.get("ban_info").isJsonObject()) {
                    desc = getStr(root.getAsJsonObject("ban_info"), "message", "");
                }
                if (desc.isEmpty()) desc = extractError(root);
                String lowerDesc = desc.toLowerCase(Locale.ROOT);

                // Если пароль временно заблокирован антибрут-лимитом VK — подсказываем вход через QR (он не использует пароль)
                if ("password".equals(grantType)
                    && (lowerDesc.contains("слишком много попыток") || lowerDesc.contains("too many"))) {
                    s.savedCode = "";
                    s.savedPassword = "";
                    LOGGER.warn("VkAuth: password grant rate-limited on VK side: {}", desc);
                    return new LoginResult.Error("Пароль временно заблокирован VK на несколько часов — нажмите кнопку «QR» для входа без пароля!");
                }

                // Если without_password запросил пароль — запрашиваем или пробуем сохранённый
                if (!"password".equals(grantType) && ("need_password".equals(errStr)
                    || lowerDesc.contains("need_password") || lowerDesc.contains("введите пароль")
                    || lowerDesc.contains("неправильный логин или пароль"))) {
                    s.preferPasswordless = false;
                    if (allowFallback && !s.savedPassword.isEmpty()) {
                        return requestTokenInternal(s, false);
                    }
                    return new LoginResult.PasswordRequired(sidToUse);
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

    // ==================== Автопродление QR/Web-токена по сессионным cookies WebView2 ====================

    public static WebRefreshResult refreshTokenFromWebCookies(String cookiesJson) {
        if (cookiesJson == null || cookiesJson.isBlank()) {
            return new WebRefreshResult(false, "", 0L, "", "Нет сохранённых cookies VK");
        }
        try {
            CookieManager cm = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
            populateCookieManager(cm, cookiesJson);

            HttpClient webClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(12))
                .cookieHandler(cm)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

            // 1) Тихий OAuth-редирект по активной сессии (сохраняет фрагмент #access_token=... в Location!)
            String curUrl = VkDeviceProfile.VK_WEB_OAUTH_URL;
            String lastBody = "";
            for (int hop = 0; hop < 10; hop++) {
                HttpRequest req = HttpRequest.newBuilder(URI.create(curUrl))
                    .timeout(Duration.ofSeconds(12))
                    .header("User-Agent", VkDeviceProfile.UA_WEB)
                    .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
                    .GET()
                    .build();
                HttpResponse<String> resp = webClient.send(req, HttpResponse.BodyHandlers.ofString());
                String loc = resp.headers().firstValue("Location").orElse("");
                if (!loc.isEmpty()) {
                    if (isFinalVkOAuthRedirect(loc)) {
                        ParsedVkHost fromLoc = parseVkHostInput(loc);
                        if (fromLoc != null && !fromLoc.accessToken().isEmpty()) {
                            LOGGER.info("VkAuth: WebView session token silently renewed via OAuth redirect");
                            return new WebRefreshResult(true, fromLoc.accessToken(), fromLoc.expiresAt(),
                                serializeCookieManager(cm, cookiesJson), "");
                        }
                    }
                    curUrl = URI.create(curUrl).resolve(loc).toString();
                    continue;
                }
                lastBody = resp.body();
                break;
            }

            // 2) Seamless connect_internal -> auth.getOauthToken (как в vk_api._api_login)
            Matcher initM = WINDOW_INIT_RE.matcher(lastBody);
            if (initM.find()) {
                try {
                    JsonObject initJson = JsonParser.parseString(initM.group(1)).getAsJsonObject();
                    String returnAuthHash = initJson.getAsJsonObject("data")
                        .getAsJsonObject("hash").get("return_auth").getAsString();
                    String loginHost = curUrl.contains("vk.ru") ? "https://login.vk.ru" : "https://login.vk.com";
                    String idOrigin = curUrl.contains("vk.ru") ? "https://id.vk.ru" : "https://id.vk.com";

                    Map<String, String> connForm = new LinkedHashMap<>();
                    connForm.put("uuid", "");
                    connForm.put("service_group", "");
                    connForm.put("return_auth_hash", returnAuthHash);
                    connForm.put("version", "1");
                    connForm.put("app_id", VkDeviceProfile.VK_HOST_CLIENT_ID);

                    HttpRequest connReq = HttpRequest.newBuilder(URI.create(loginHost + "/?act=connect_internal"))
                        .timeout(Duration.ofSeconds(12))
                        .header("User-Agent", VkDeviceProfile.UA_WEB)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .header("Origin", idOrigin)
                        .POST(HttpRequest.BodyPublishers.ofString(encodeForm(connForm)))
                        .build();
                    JsonObject connResp = JsonParser.parseString(
                        webClient.send(connReq, HttpResponse.BodyHandlers.ofString()).body()
                    ).getAsJsonObject();
                    if ("okay".equals(getStr(connResp, "type", "")) && connResp.has("data")) {
                        JsonObject data = connResp.getAsJsonObject("data");
                        String authTok = getStr(data, "access_token", "");
                        String authUserHash = getStr(data, "auth_user_hash", "");
                        if (!authTok.isEmpty()) {
                            Map<String, String> oauthForm = new LinkedHashMap<>();
                            oauthForm.put("hash", returnAuthHash);
                            oauthForm.put("auth_user_hash", authUserHash);
                            oauthForm.put("app_id", VkDeviceProfile.VK_HOST_CLIENT_ID);
                            oauthForm.put("client_id", VkDeviceProfile.VK_HOST_CLIENT_ID);
                            oauthForm.put("scope", "audio,offline");
                            oauthForm.put("access_token", authTok);
                            oauthForm.put("is_seamless_auth", "1");
                            oauthForm.put("v", "5.207");

                            HttpRequest oaReq = HttpRequest.newBuilder(URI.create(VkDeviceProfile.API_BASE + "/method/auth.getOauthToken"))
                                .timeout(Duration.ofSeconds(12))
                                .header("User-Agent", VkDeviceProfile.UA_WEB)
                                .header("Content-Type", "application/x-www-form-urlencoded")
                                .POST(HttpRequest.BodyPublishers.ofString(encodeForm(oauthForm)))
                                .build();
                            JsonObject oaRoot = JsonParser.parseString(
                                webClient.send(oaReq, HttpResponse.BodyHandlers.ofString()).body()
                            ).getAsJsonObject();
                            if (oaRoot.has("response") && oaRoot.get("response").isJsonObject()) {
                                JsonObject r = oaRoot.getAsJsonObject("response");
                                String newTok = getStr(r, "access_token", "");
                                if (!newTok.isEmpty()) {
                                    LOGGER.info("VkAuth: WebView session token renewed via auth.getOauthToken");
                                    return new WebRefreshResult(true, newTok, parseExpiresAt(r),
                                        serializeCookieManager(cm, cookiesJson), "");
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    LOGGER.debug("VkAuth: connect_internal fallback skipped: {}", e.getMessage());
                }
            }

            // 3) Фолбэк через login.vk.{com,ru}/?act=web_token
            for (String[] pair : new String[][]{
                {"https://login.vk.com/?act=web_token", "https://vk.com"},
                {"https://login.vk.ru/?act=web_token", "https://vk.ru"}
            }) {
                HttpRequest wtReq = HttpRequest.newBuilder(URI.create(pair[0]))
                    .timeout(Duration.ofSeconds(12))
                    .header("User-Agent", VkDeviceProfile.UA_WEB)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Origin", pair[1])
                    .header("Referer", pair[1] + "/")
                    .POST(HttpRequest.BodyPublishers.ofString("version=1&app_id=" + VkDeviceProfile.VK_HOST_CLIENT_ID))
                    .build();
                String body = webClient.send(wtReq, HttpResponse.BodyHandlers.ofString()).body();
                JsonObject wt = JsonParser.parseString(body).getAsJsonObject();
                JsonObject data = wt.has("data") && wt.get("data").isJsonObject() ? wt.getAsJsonObject("data") : wt;
                String newTok = getStr(data, "access_token", "");
                if (!newTok.isEmpty()) {
                    long exp = 0L;
                    if (data.has("expires") && !data.get("expires").isJsonNull()) {
                        try { exp = data.get("expires").getAsLong(); } catch (Exception ignored) {}
                    }
                    if (exp <= 0L) exp = parseExpiresAt(data);
                    LOGGER.info("VkAuth: WebView session token renewed via act=web_token");
                    return new WebRefreshResult(true, newTok, exp, serializeCookieManager(cm, cookiesJson), "");
                }
            }

            return new WebRefreshResult(false, "", 0L, cookiesJson, "Сессия cookies VK истекла — войдите заново через QR");
        } catch (Exception e) {
            return new WebRefreshResult(false, "", 0L, cookiesJson, "Ошибка продления по cookies: " + safeMsg(e));
        }
    }

    private static void populateCookieManager(CookieManager cm, String cookiesJson) {
        JsonArray arr = JsonParser.parseString(cookiesJson).getAsJsonArray();
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            String name = getStr(o, "name", "");
            String val = getStr(o, "value", "");
            String domain = getStr(o, "domain", ".vk.com");
            String path = getStr(o, "path", "/");
            boolean secure = getBool(o, "secure", true);
            if (name.isEmpty()) continue;

            addCookieForDomain(cm, domain, path, name, val, secure);
            // Зеркалируем между .vk.com и .vk.ru на случай кросс-доменного редиректа VK ID
            if (domain.endsWith("vk.com")) {
                addCookieForDomain(cm, domain.substring(0, domain.length() - 6) + "vk.ru", path, name, val, secure);
            } else if (domain.endsWith("vk.ru")) {
                addCookieForDomain(cm, domain.substring(0, domain.length() - 5) + "vk.com", path, name, val, secure);
            }
        }
    }

    private static void addCookieForDomain(CookieManager cm, String domain, String path,
                                           String name, String val, boolean secure) {
        try {
            String host = domain.startsWith(".") ? domain.substring(1) : domain;
            HttpCookie hc = new HttpCookie(name, val);
            hc.setDomain(domain);
            hc.setPath(path.isEmpty() ? "/" : path);
            hc.setSecure(secure);
            hc.setVersion(0);
            cm.getCookieStore().add(URI.create("https://" + host), hc);
        } catch (Exception ignored) {}
    }

    private static String serializeCookieManager(CookieManager cm, String fallbackJson) {
        try {
            List<HttpCookie> cookies = cm.getCookieStore().getCookies();
            if (cookies.isEmpty()) return fallbackJson;
            JsonArray arr = new JsonArray();
            Set<String> seen = new LinkedHashSet<>();
            for (HttpCookie c : cookies) {
                if (c.getName() == null || c.getValue() == null || c.getValue().isEmpty()) continue;
                String dom = c.getDomain() == null ? ".vk.com" : c.getDomain();
                String path = c.getPath() == null ? "/" : c.getPath();
                if (!seen.add(dom + "|" + path + "|" + c.getName())) continue;
                JsonObject o = new JsonObject();
                o.addProperty("domain", dom);
                o.addProperty("path", path);
                o.addProperty("name", c.getName());
                o.addProperty("value", c.getValue());
                o.addProperty("secure", c.getSecure());
                arr.add(o);
            }
            return arr.isEmpty() ? fallbackJson : GSON.toJson(arr);
        } catch (Exception e) {
            return fallbackJson;
        }
    }

    // ==================== Exchange / Refresh (2274003) / Validate ====================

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
            var ordered = List.of(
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
                String err = extractError(root);
                LOGGER.warn("VkAuth: validateToken failed (len={}, prefix={}): {}",
                    accessToken.length(),
                    accessToken.substring(0, Math.min(6, accessToken.length())),
                    err);
                return new ValidationResult(false, "", err);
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
        if (!obj.has(key) || obj.get(key).isJsonNull()) return def;
        try {
            return obj.get(key).getAsString();
        } catch (Exception e) {
            return def;
        }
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

    private static String stripBom(String s) {
        if (s == null) return "";
        int i = 0;
        while (i < s.length() && s.charAt(i) == '\uFEFF') i++;
        return i == 0 ? s : s.substring(i);
    }

    private static String safeMsg(Throwable t) {
        String m = t.getMessage();
        return (m == null || m.isBlank()) ? t.getClass().getSimpleName() : m;
    }
}
