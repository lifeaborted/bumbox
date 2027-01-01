// src/main/java/com/customdiscs/ui/AuthScreen.java
package com.customdiscs.ui;

import com.customdiscs.data.FavoritesCache;
import com.customdiscs.data.TokenStore;
import com.customdiscs.services.VkAuthClient;
import com.customdiscs.services.VkDeviceProfile;
import com.customdiscs.services.WebViewAuthLauncher;
import com.customdiscs.services.YandexAuthHelper;
import com.customdiscs.services.YouTubeExtractor;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import javax.imageio.ImageIO;

public class AuthScreen extends Screen {
    private static final int QR_SIZE = 96;
    private static final HttpClient CAPTCHA_HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();

    private enum VkStep { IDLE, PASSWORD, CODE, CAPTCHA }

    private final Screen parent;
    private TokenStore tokens;

    private EditBox vkLoginBox;
    private EditBox vkPassBox;
    private EditBox vkCodeBox;
    private EditBox vkHostBox;
    private EditBox yandexBox;
    private EditBox youtubeCookiesBox;
    private EditBox soundcloudBox;

    private Button vkLoginBtn;
    private Button vkPushBtn;
    private Button vkQrBtn;
    private Button vkHostApplyBtn;
    private Button yandexApplyBtn;
    private Button openCaptchaBtn;
    private Button closeCaptchaBtn;
    private boolean captchaPopupOpen;

    private VkAuthClient.LoginSession loginSession;
    private VkStep vkStep = VkStep.IDLE;
    private String captchaRedirectUri = "";

    private ResourceLocation previewTextureId;
    private String previewCaption = "";
    private String previewLabel = "Капча VK";
    private String statusText = "VK: нажмите «QR» (вход по QR + 6 цифр с автопродл.) или телефон + «Войти»";

    public AuthScreen(Screen parent) {
        super(Component.literal("Аккаунты музыкальных сервисов"));
        this.parent = parent;
        this.tokens = TokenStore.load();
    }

    @Override
    protected void init() {
        int colW = 246;
        int left = width / 2 - colW / 2;
        int vkY = 24;

        // --- VK Android (2274003): телефон/email + (пароль + 2FA) ИЛИ беспарольный Push в VK ---
        vkLoginBox = new EditBox(font, left, vkY + 11, 121, 16, Component.literal("VK login"));
        vkLoginBox.setMaxLength(128);
        vkLoginBox.setHint(Component.literal("Телефон или email"));
        addRenderableWidget(vkLoginBox);

        vkPassBox = new EditBox(font, left + 125, vkY + 11, 121, 16, Component.literal("VK password"));
        vkPassBox.setMaxLength(128);
        vkPassBox.setHint(Component.literal("Пароль (опц.)"));
        vkPassBox.setFormatter((s, pos) -> FormattedCharSequence.forward("*".repeat(s.length()), Style.EMPTY));
        addRenderableWidget(vkPassBox);

        vkCodeBox = new EditBox(font, left, vkY + 31, 82, 16, Component.literal("2FA/Push/Captcha"));
        vkCodeBox.setMaxLength(64);
        vkCodeBox.setHint(Component.literal("Код 2FA/Push"));
        addRenderableWidget(vkCodeBox);

        vkLoginBtn = addRenderableWidget(Button.builder(Component.literal("Войти"), btn -> submitVkLogin())
            .bounds(left + 85, vkY + 30, 42, 18).build());

        vkPushBtn = addRenderableWidget(Button.builder(Component.literal("Код"), btn -> submitVkPush())
            .bounds(left + 129, vkY + 30, 36, 18).build());

        vkQrBtn = addRenderableWidget(Button.builder(Component.literal("QR"), btn -> startVkQrWebView())
            .bounds(left + 167, vkY + 30, 40, 18).build());

        addRenderableWidget(Button.builder(Component.literal("Выход"), btn -> {
            resetVkLoginState();
            saveTokens(tokens.withVk("", "", "", tokens.vkDeviceId(), "", "", 0L, ""));
            statusText = "Токен VK удалён";
        }).bounds(left + 209, vkY + 30, 37, 18).build());

        // --- VK: Ручная вставка URL с VKHost (резервный вариант без WebView2) ---
        addRenderableWidget(Button.builder(Component.literal("VKHost"), btn ->
            Util.getPlatform().openUri(VkDeviceProfile.VK_HOST_URL))
            .bounds(left, vkY + 51, 48, 18).build());

        vkHostBox = new EditBox(font, left + 51, vkY + 52, 161, 16, Component.literal("VKHost URL"));
        vkHostBox.setMaxLength(1024);
        vkHostBox.setHint(Component.literal("URL blank.html / токен"));
        addRenderableWidget(vkHostBox);

        vkHostApplyBtn = addRenderableWidget(Button.builder(Component.literal("OK"), btn -> applyVkInput(vkHostBox.getValue(), ""))
            .bounds(left + 215, vkY + 51, 31, 18).build());

        // --- Yandex ---
        int yaY = vkY + 78;
        addRenderableWidget(Button.builder(Component.literal("WebView Яндекс"), btn -> launchWebView("yandex"))
            .bounds(left, yaY + 11, 102, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Браузер"), btn ->
            Util.getPlatform().openUri(YandexAuthHelper.AUTHORIZE_URL))
            .bounds(left + 105, yaY + 11, 68, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Выйти"), btn -> {
            saveTokens(tokens.withYandex("", ""));
            statusText = "Токен Яндекса удалён";
        }).bounds(left + 176, yaY + 11, 70, 18).build());

        yandexBox = new EditBox(font, left, yaY + 33, 212, 16, Component.literal("Yandex URL"));
        yandexBox.setMaxLength(1024);
        yandexBox.setHint(Component.literal("URL после входа или токен"));
        addRenderableWidget(yandexBox);

        yandexApplyBtn = addRenderableWidget(Button.builder(Component.literal("OK"), btn -> applyYandex())
            .bounds(left + 215, yaY + 32, 31, 18).build());

        // --- YouTube cookies (optional + WebView2) ---
        int ytY = yaY + 56;
        youtubeCookiesBox = new EditBox(font, left, ytY + 11, 120, 16, Component.literal("YouTube cookies"));
        youtubeCookiesBox.setMaxLength(32768);
        youtubeCookiesBox.setHint(Component.literal("cookies.txt или Cookie"));
        if (tokens.hasYoutubeCookies()) {
            youtubeCookiesBox.setValue(tokens.youtubeCookies());
        }
        addRenderableWidget(youtubeCookiesBox);

        addRenderableWidget(Button.builder(Component.literal("Web"), btn -> launchWebView("youtube"))
            .bounds(left + 123, ytY + 10, 34, 18).build());

        addRenderableWidget(Button.builder(Component.literal("Сохр."), btn -> {
            String raw = youtubeCookiesBox.getValue().trim();
            if (raw.isEmpty()) {
                saveTokens(tokens.withYoutubeCookies(""));
                statusText = "Cookies YouTube очищены";
                return;
            }
            String normalized = YouTubeExtractor.normalizeCookiesInput(raw);
            int count = YouTubeExtractor.countCookiePairs(normalized);
            if (count == 0) {
                statusText = YouTubeExtractor.looksLikeFilePath(raw)
                    ? "Файл cookies.txt не найден или не содержит кук YouTube"
                    : "Не удалось распознать куки YouTube (нужен cookies.txt или SAPISID=...)";
                return;
            }
            boolean hasSapisid = !YouTubeExtractor.generateSapisidHash(normalized, "https://www.youtube.com").isEmpty();
            saveTokens(tokens.withYoutubeCookies(normalized));
            youtubeCookiesBox.setValue(normalized);
            statusText = "Cookies YT сохранены (" + count + " шт., SAPISID: " + (hasSapisid ? "да" : "нет") + ")";
        }).bounds(left + 160, ytY + 10, 42, 18).build());

        addRenderableWidget(Button.builder(Component.literal("Сброс"), btn -> {
            youtubeCookiesBox.setValue("");
            saveTokens(tokens.withYoutubeCookies(""));
            statusText = "Cookies YouTube удалены";
        }).bounds(left + 205, ytY + 10, 41, 18).build());

        // --- SoundCloud profile (for likes/favorites) ---
        int scY = ytY + 34;
        soundcloudBox = new EditBox(font, left, scY + 10, 156, 16, Component.literal("SoundCloud profile"));
        soundcloudBox.setMaxLength(256);
        soundcloudBox.setHint(Component.literal("Ник или URL SoundCloud"));
        if (tokens.hasSoundcloudProfile()) {
            soundcloudBox.setValue(tokens.soundcloudProfile());
        }
        addRenderableWidget(soundcloudBox);

        addRenderableWidget(Button.builder(Component.literal("Сохр."), btn -> {
            String sc = soundcloudBox.getValue().trim();
            saveTokens(tokens.withSoundcloudProfile(sc));
            statusText = sc.isEmpty() ? "Профиль SoundCloud очищен" : "SoundCloud сохранён: " + sc;
        }).bounds(left + 160, scY + 9, 42, 18).build());

        addRenderableWidget(Button.builder(Component.literal("Сброс"), btn -> {
            soundcloudBox.setValue("");
            saveTokens(tokens.withSoundcloudProfile(""));
            statusText = "Профиль SoundCloud удалён";
        }).bounds(left + 205, scY + 9, 41, 18).build());

        // Кнопка открытия/закрытия всплывающей капчи (появляется только при активной капче)
        int popX = width / 2 - (QR_SIZE + 16) / 2;
        int popY = Math.max(24, height / 2 - (QR_SIZE + 52) / 2);
        openCaptchaBtn = addRenderableWidget(Button.builder(Component.literal("Открыть капчу"), btn -> {
            if (!captchaRedirectUri.isEmpty()) Util.getPlatform().openUri(captchaRedirectUri);
        }).bounds(popX + 4, popY + QR_SIZE + 26, QR_SIZE + 8, 18).build());
        openCaptchaBtn.visible = captchaPopupOpen && !captchaRedirectUri.isEmpty();

        closeCaptchaBtn = addRenderableWidget(Button.builder(Component.literal("×"), btn -> {
            captchaPopupOpen = false;
            openCaptchaBtn.visible = false;
            closeCaptchaBtn.visible = false;
        }).bounds(popX + QR_SIZE + 1, popY + 3, 12, 12).build());
        closeCaptchaBtn.visible = captchaPopupOpen;

        addRenderableWidget(Button.builder(Component.literal("Готово"), btn -> onClose())
            .bounds(width / 2 - 50, height - 24, 100, 18).build());
    }

    private void resetVkLoginState() {
        loginSession = null;
        vkStep = VkStep.IDLE;
        captchaRedirectUri = "";
        captchaPopupOpen = false;
        if (openCaptchaBtn != null) openCaptchaBtn.visible = false;
        if (closeCaptchaBtn != null) closeCaptchaBtn.visible = false;
        if (vkLoginBtn != null) {
            vkLoginBtn.active = true;
            vkLoginBtn.setMessage(Component.literal("Войти"));
        }
        if (vkPushBtn != null) vkPushBtn.active = true;
        if (vkCodeBox != null) vkCodeBox.setValue("");
        previewLabel = "Капча VK";
        previewCaption = "";
        releasePreviewTexture();
    }

    /** Отправляет одноразовый код (Push / Email / SMS) на чистом sid для входа в VK Android 2274003. */
    private void submitVkPush() {
        String login = vkLoginBox.getValue().trim();
        if (login.isEmpty()) {
            statusText = "Сначала введите номер телефона или email VK, затем нажмите «Код»";
            setFocused(vkLoginBox);
            return;
        }
        String deviceId = tokens.ensureVkDeviceId();
        if (tokens.vkDeviceId().isBlank()) {
            saveTokens(tokens.withVkDeviceId(deviceId));
        }

        // Всегда создаём новую сессию, чтобы не слать код на уже использованный sid!
        loginSession = new VkAuthClient.LoginSession(deviceId, tokens.vkTrustedHash());
        final VkAuthClient.LoginSession sess = loginSession;
        String pass = vkPassBox.getValue();
        vkLoginBtn.active = false;
        vkPushBtn.active = false;
        statusText = "Запрос одноразового кода VK (Push / Email / SMS)...";
        Thread.ofVirtual().start(() -> handleVkLoginResult(sess, VkAuthClient.requestPushCode(sess, login, pass)));
    }

    private void submitVkLogin() {
        String deviceId = tokens.ensureVkDeviceId();
        if (tokens.vkDeviceId().isBlank()) {
            saveTokens(tokens.withVkDeviceId(deviceId));
        }

        String currentNormalizedLogin = VkAuthClient.normalizeLogin(vkLoginBox.getValue());
        if (loginSession != null && !currentNormalizedLogin.isEmpty()
            && !currentNormalizedLogin.equals(loginSession.login)) {
            resetVkLoginState();
        }

        if (vkStep == VkStep.IDLE || loginSession == null) {
            String login = vkLoginBox.getValue().trim();
            String pass = vkPassBox.getValue();
            String initialCode = vkCodeBox.getValue().trim();
            if (login.isEmpty()) {
                statusText = "Введите телефон или email VK";
                setFocused(vkLoginBox);
                return;
            }
            loginSession = new VkAuthClient.LoginSession(deviceId, tokens.vkTrustedHash());
            vkLoginBtn.active = false;
            vkPushBtn.active = false;
            statusText = "Проверка учётной записи VK Android (2274003)...";
            final VkAuthClient.LoginSession sess = loginSession;
            Thread.ofVirtual().start(() ->
                handleVkLoginResult(sess, VkAuthClient.startLogin(sess, login, pass, initialCode, false))
            );
            return;
        }

        final VkAuthClient.LoginSession sess = loginSession;
        // Подхватываем пароль, если пользователь дописал его уже на шаге ввода 2FA-кода
        if (!vkPassBox.getValue().isEmpty()) {
            sess.savedPassword = vkPassBox.getValue();
        }

        vkLoginBtn.active = false;
        vkPushBtn.active = false;
        switch (vkStep) {
            case PASSWORD -> {
                String pass = vkPassBox.getValue();
                if (pass.isEmpty()) {
                    vkLoginBtn.active = true;
                    vkPushBtn.active = true;
                    statusText = "Введите пароль VK (или нажмите «QR» для входа без пароля)";
                    setFocused(vkPassBox);
                    return;
                }
                statusText = "Отправка пароля VK...";
                Thread.ofVirtual().start(() -> handleVkLoginResult(sess, VkAuthClient.submitPassword(sess, pass)));
            }
            case CODE -> {
                String code = vkCodeBox.getValue().trim();
                if (code.isEmpty()) {
                    vkLoginBtn.active = true;
                    vkPushBtn.active = true;
                    statusText = "Введите 6-значный код подтверждения и нажмите «Отпр.»";
                    setFocused(vkCodeBox);
                    return;
                }
                statusText = "Проверка 6-значного кода через ecosystem.checkOtp...";
                Thread.ofVirtual().start(() -> handleVkLoginResult(sess, VkAuthClient.submitCode(sess, code)));
            }
            case CAPTCHA -> {
                String key = vkCodeBox.getValue().trim();
                if (key.isEmpty()) {
                    vkLoginBtn.active = true;
                    vkPushBtn.active = true;
                    statusText = "Введите текст с картинки капчи";
                    setFocused(vkCodeBox);
                    return;
                }
                statusText = "Отправка капчи...";
                Thread.ofVirtual().start(() -> handleVkLoginResult(sess, VkAuthClient.submitCaptcha(sess, key)));
            }
            case IDLE -> {}
        }
    }

    private void handleVkLoginResult(VkAuthClient.LoginSession sess, VkAuthClient.LoginResult result) {
        minecraft.execute(() -> {
            if (sess != loginSession) return;
            vkLoginBtn.active = true;
            vkPushBtn.active = true;
            switch (result) {
                case VkAuthClient.LoginResult.PasswordRequired p -> {
                    vkStep = VkStep.PASSWORD;
                    setFocused(vkPassBox);
                    vkLoginBtn.setMessage(Component.literal("Далее"));
                    captchaRedirectUri = "";
                    openCaptchaBtn.visible = false;
                    statusText = sess.otpVerified
                        ? "Код 2FA подтверждён! Введите пароль и «Далее» (либо нажмите «QR» без пароля)"
                        : "Введите пароль VK и нажмите «Далее» (либо нажмите «QR» без пароля)";
                }
                case VkAuthClient.LoginResult.CodeRequired c -> {
                    vkStep = VkStep.CODE;
                    vkCodeBox.setValue("");
                    setFocused(vkCodeBox);
                    vkLoginBtn.setMessage(Component.literal("Отпр."));
                    captchaRedirectUri = "";
                    openCaptchaBtn.visible = false;
                    String hint = c.phoneMask().isEmpty()
                        ? c.verificationMethod()
                        : (c.verificationMethod() + ", " + c.phoneMask());
                    statusText = "Введите 6-значный код (" + hint + ") → «Отпр.»";
                }
                case VkAuthClient.LoginResult.CaptchaRequired cap -> {
                    vkStep = VkStep.CAPTCHA;
                    vkCodeBox.setValue("");
                    setFocused(vkCodeBox);
                    vkLoginBtn.setMessage(Component.literal("Отпр."));
                    captchaRedirectUri = cap.redirectUri();
                    captchaPopupOpen = true;
                    openCaptchaBtn.visible = !captchaRedirectUri.isEmpty();
                    if (closeCaptchaBtn != null) closeCaptchaBtn.visible = true;
                    previewLabel = "Капча VK";
                    previewCaption = "Введите текст с фото";
                    statusText = "VK запросил капчу — введите её в поле кода и нажмите «Отпр.»";
                    if (!cap.captchaImg().isEmpty()) {
                        loadCaptchaPreview(cap.captchaImg(), sess);
                    }
                }
                case VkAuthClient.LoginResult.Success ok -> {
                    var b = ok.bundle();
                    vkPassBox.setValue("");
                    resetVkLoginState();
                    saveTokens(tokens.withVk(
                        b.accessToken(), b.secret(), b.userId(),
                        sess.deviceId, b.trustedHash(), "native", b.expiresAt(), ""
                    ));
                    statusText = b.secret().isEmpty()
                        ? "VK Android подключён (ID " + b.userId() + ")"
                        : "VK Android подключён с автопродлением (ID " + b.userId() + ")";
                }
                case VkAuthClient.LoginResult.Error err -> {
                    if ((vkStep == VkStep.CODE || vkStep == VkStep.CAPTCHA || vkStep == VkStep.PASSWORD)
                        && !sess.sid.isEmpty()) {
                        if (vkStep == VkStep.CODE || vkStep == VkStep.CAPTCHA) {
                            vkCodeBox.setValue("");
                            setFocused(vkCodeBox);
                        }
                        statusText = err.message() + " (повторите или нажмите «QR»)";
                    } else {
                        resetVkLoginState();
                        statusText = err.message();
                    }
                }
            }
        });
    }

    private void loadCaptchaPreview(String imgUrl, VkAuthClient.LoginSession sess) {
        Thread.ofVirtual().start(() -> {
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(imgUrl))
                    .timeout(Duration.ofSeconds(6))
                    .header("User-Agent", VkDeviceProfile.UA_AUTH)
                    .GET()
                    .build();
                HttpResponse<byte[]> resp = CAPTCHA_HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray());
                if (resp.statusCode() != 200) return;
                BufferedImage src = ImageIO.read(new ByteArrayInputStream(resp.body()));
                if (src == null) return;
                NativeImage img = new NativeImage(QR_SIZE, QR_SIZE, false);
                for (int y = 0; y < QR_SIZE; y++) {
                    int sy = Math.min(src.getHeight() - 1, y * src.getHeight() / QR_SIZE);
                    for (int x = 0; x < QR_SIZE; x++) {
                        int sx = Math.min(src.getWidth() - 1, x * src.getWidth() / QR_SIZE);
                        int rgb = src.getRGB(sx, sy);
                        int r = (rgb >> 16) & 0xFF;
                        int g = (rgb >> 8) & 0xFF;
                        int b = rgb & 0xFF;
                        img.setPixelRGBA(x, y, 0xFF000000 | (b << 16) | (g << 8) | r);
                    }
                }
                minecraft.execute(() -> {
                    if (sess != loginSession || vkStep != VkStep.CAPTCHA) {
                        img.close();
                        return;
                    }
                    releasePreviewTexture();
                    previewTextureId = minecraft.getTextureManager().register("customdiscs_vk_captcha", new DynamicTexture(img));
                });
            } catch (Exception ignored) {}
        });
    }

    /**
     * Открывает официальный экран VK ID в WebView2 (AuthHelper.exe):
     * показывает QR-код VK + поле для нового 6-значного кода доступа с телефона
     * и сохраняет токен вместе с долгоживущими cookies для автоматического продления в фоне.
     */
    private void startVkQrWebView() {
        resetVkLoginState();
        if (WebViewAuthLauncher.isAvailable()) {
            launchWebView("vk");
        } else {
            Util.getPlatform().openUri(VkDeviceProfile.VK_WEB_OAUTH_URL);
            statusText = "Открыто окно VK в браузере (QR + 6 цифр) — вставьте итоговый URL blank.html ниже";
        }
    }

    private void launchWebView(String mode) {
        if (!WebViewAuthLauncher.isAvailable()) {
            statusText = "AuthHelper.exe (WebView2) не найден — используйте кнопку браузера и вставку URL";
            return;
        }
        statusText = "vk".equals(mode)
            ? "Окно QR открыто: отсканируйте QR в приложении VK и введите 6-значный код с телефона…"
            : "Открыто окно WebView2 (" + mode.toUpperCase(Locale.ROOT) + ")…";
        Thread.ofVirtual().start(() -> {
            try {
                String result = WebViewAuthLauncher.runAuth(mode);
                minecraft.execute(() -> {
                    switch (mode) {
                        case "vk" -> {
                            VkAuthClient.WebViewVkOutput out = VkAuthClient.parseWebViewVkOutput(result);
                            if (out == null) {
                                statusText = "Не удалось прочитать токен VK из WebView2";
                                return;
                            }
                            applyVkParsed(out.parsed(), out.webCookiesJson(), "qr_webview");
                        }
                        case "yandex" -> {
                            yandexBox.setValue(result);
                            applyYandex();
                        }
                        case "youtube" -> {
                            String normalized = YouTubeExtractor.normalizeCookiesInput(result);
                            int count = YouTubeExtractor.countCookiePairs(normalized);
                            boolean hasSapisid = !YouTubeExtractor.generateSapisidHash(normalized, "https://www.youtube.com").isEmpty();
                            saveTokens(tokens.withYoutubeCookies(normalized));
                            youtubeCookiesBox.setValue(normalized);
                            statusText = "Cookies YT из WebView2 сохранены (" + count + " шт., SAPISID: " + (hasSapisid ? "да" : "нет") + ")";
                        }
                    }
                });
            } catch (Exception ex) {
                minecraft.execute(() -> statusText = "WebView2: " + ex.getMessage());
            }
        });
    }

    private void applyVkInput(String rawInput, String webCookiesJson) {
        VkAuthClient.WebViewVkOutput out = VkAuthClient.parseWebViewVkOutput(rawInput);
        if (out == null) {
            statusText = "Не найден access_token в ссылке/строке VK";
            return;
        }
        String cookies = !webCookiesJson.isEmpty() ? webCookiesJson : out.webCookiesJson();
        applyVkParsed(out.parsed(), cookies, cookies.isEmpty() ? "vkhost" : "qr_webview");
    }

    private void applyVkParsed(VkAuthClient.ParsedVkHost parsed, String webCookiesJson, String sourceTag) {
        vkHostApplyBtn.active = false;
        statusText = "Проверка токена VK...";
        String deviceId = tokens.ensureVkDeviceId();

        Thread.ofVirtual().start(() -> {
            String secret = parsed.secret();
            if (secret.isEmpty() && !"qr_webview".equals(sourceTag) && !"vkhost".equals(sourceTag)) {
                secret = VkAuthClient.exchangeTokenForSecret(parsed.accessToken(), deviceId);
            }
            VkAuthClient.ValidationResult vr = VkAuthClient.validateToken(parsed.accessToken(), secret);
            String finalSecret = secret;
            minecraft.execute(() -> {
                vkHostApplyBtn.active = true;
                if (!vr.ok()) {
                    statusText = "Ошибка токена VK: " + vr.error();
                    return;
                }
                String userId = !vr.userId().isEmpty() ? vr.userId() : parsed.userId();
                saveTokens(tokens.withVk(
                    parsed.accessToken(), finalSecret, userId,
                    deviceId, tokens.vkTrustedHash(), sourceTag, parsed.expiresAt(), webCookiesJson
                ));
                vkHostBox.setValue("");
                boolean autoRenew = !finalSecret.isEmpty() || !webCookiesJson.isEmpty();
                statusText = autoRenew
                    ? "VK подключён с автопродлением (ID " + userId + ")"
                    : "VK подключён: суточный токен (ID " + userId + ")";
            });
        });
    }

    private void applyYandex() {
        String token = YandexAuthHelper.parseTokenInput(yandexBox.getValue());
        if (token.isEmpty()) {
            statusText = "Вставьте URL с access_token или сам токен Яндекса";
            return;
        }
        yandexApplyBtn.active = false;
        statusText = "Проверка токена Яндекс Музыки...";

        Thread.ofVirtual().start(() -> {
            YandexAuthHelper.ValidationResult vr = YandexAuthHelper.validateToken(token);
            minecraft.execute(() -> {
                yandexApplyBtn.active = true;
                if (!vr.ok()) {
                    statusText = "Ошибка Яндекса: " + vr.error();
                    return;
                }
                saveTokens(tokens.withYandex(token, vr.userId()));
                yandexBox.setValue("");
                String label = !vr.login().isEmpty() ? vr.login() : ("UID " + vr.userId());
                statusText = "Яндекс Музыка подключена (" + label + ")";
            });
        });
    }

    private void releasePreviewTexture() {
        if (previewTextureId != null) {
            minecraft.getTextureManager().release(previewTextureId);
            previewTextureId = null;
        }
    }

    private void saveTokens(TokenStore updated) {
        TokenStore prev = this.tokens;
        this.tokens = updated;
        if (prev != null) {
            if (!java.util.Objects.equals(prev.vkToken(), updated.vkToken())
                || !java.util.Objects.equals(prev.vkUserId(), updated.vkUserId())) {
                FavoritesCache.clear("vk");
            }
            if (!java.util.Objects.equals(prev.yandexToken(), updated.yandexToken())) {
                FavoritesCache.clear("yandex");
            }
            if (!java.util.Objects.equals(prev.youtubeCookies(), updated.youtubeCookies())) {
                FavoritesCache.clear("youtube");
            }
            if (!java.util.Objects.equals(prev.soundcloudProfile(), updated.soundcloudProfile())) {
                FavoritesCache.clear("soundcloud");
            }
        }
        try {
            updated.save();
        } catch (Exception e) {
            statusText = "Ошибка записи config: " + e.getMessage();
        }
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(g, mouseX, mouseY, partialTick);
        int panelW = 268;
        int panelH = Math.min(height - 12, 242);
        int px = width / 2 - panelW / 2;
        int py = 4;
        ModUiTheme.drawPanel(g, px, py, panelW, panelH);
        ModUiTheme.drawHeaderAccent(g, px + 6, py + 6, 10, ModUiTheme.PEACH);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);

        int colW = 246;
        int left = width / 2 - colW / 2;

        g.drawCenteredString(font, title, width / 2, 8, ModUiTheme.PEACH);

        String vkState;
        int vkColor;
        if (tokens.hasVk()) {
            if (tokens.isVkExpired() && !tokens.canRefreshVk()) {
                vkState = "токен истёк";
                vkColor = ModUiTheme.LIVE;
            } else {
                String suffix;
                if (tokens.canRefreshVk()) {
                    suffix = ", автопродл.";
                } else if (tokens.vkExpiresAt() > 0) {
                    long leftHours = Math.max(0, (tokens.vkExpiresAt() - Instant.now().getEpochSecond()) / 3600L);
                    suffix = ", ~" + leftHours + " ч";
                } else {
                    suffix = "";
                }
                vkState = "ID " + (tokens.vkUserId().isEmpty() ? "?" : tokens.vkUserId()) + suffix;
                vkColor = ModUiTheme.MINT;
            }
        } else {
            vkState = "не выполнен";
            vkColor = ModUiTheme.MUTED;
        }
        g.drawString(font, "VK Музыка (" + vkState + ")", left, 24, vkColor, false);

        String yaState = tokens.hasYandex()
            ? (tokens.yandexUserId().isEmpty() ? "подключён" : "UID " + tokens.yandexUserId())
            : "не выполнен";
        g.drawString(font, "Яндекс Музыка (" + yaState + ")", left, 102,
            tokens.hasYandex() ? ModUiTheme.MINT : ModUiTheme.MUTED, false);

        String ytState = tokens.hasYoutubeCookies() ? "cookies заданы" : "гость (VisionOS)";
        g.drawString(font, "YouTube (" + ytState + ")", left, 158,
            tokens.hasYoutubeCookies() ? ModUiTheme.MINT : ModUiTheme.MUTED, false);

        String scState = tokens.hasSoundcloudProfile() ? tokens.soundcloudProfile() : "не задан";
        g.drawString(font, "SoundCloud (" + scState + ")", left, 192,
            tokens.hasSoundcloudProfile() ? ModUiTheme.MINT : ModUiTheme.MUTED, false);

        // Всплывающий блок капчи/QR — появляется ТОЛЬКО при активной капче
        if (captchaPopupOpen) {
            int popW = QR_SIZE + 16;
            int popH = QR_SIZE + 50;
            int popX = width / 2 - popW / 2;
            int popY = Math.max(24, height / 2 - (QR_SIZE + 52) / 2);
            ModUiTheme.drawPanel(g, popX, popY, popW, popH);
            g.drawString(font, previewLabel, popX + 6, popY + 5, ModUiTheme.PEACH, false);
            int imgX = popX + 8;
            int imgY = popY + 18;
            ModUiTheme.drawWell(g, imgX - 1, imgY - 1, QR_SIZE + 2, QR_SIZE + 2);
            if (previewTextureId != null) {
                g.blit(previewTextureId, imgX, imgY, QR_SIZE, QR_SIZE, 0, 0, QR_SIZE, QR_SIZE, QR_SIZE, QR_SIZE);
            } else {
                g.drawCenteredString(font, "Загрузка…", imgX + QR_SIZE / 2, imgY + QR_SIZE / 2 - 4, ModUiTheme.MUTED);
            }
            if (!previewCaption.isEmpty()) {
                String clippedCap = font.width(previewCaption) > QR_SIZE + 4
                    ? font.plainSubstrByWidth(previewCaption, QR_SIZE - 4) + "…" : previewCaption;
                g.drawCenteredString(font, clippedCap, popX + popW / 2, imgY + QR_SIZE + 2, ModUiTheme.PEACH_DIM);
            }
            if (openCaptchaBtn != null && openCaptchaBtn.visible) {
                openCaptchaBtn.render(g, mouseX, mouseY, partialTick);
            }
            if (closeCaptchaBtn != null && closeCaptchaBtn.visible) {
                closeCaptchaBtn.render(g, mouseX, mouseY, partialTick);
            }
        }

        String clipped = font.width(statusText) > width - 20
            ? font.plainSubstrByWidth(statusText, width - 28) + "…" : statusText;
        g.drawCenteredString(font, clipped, width / 2, height - 36, ModUiTheme.PEACH);
    }

    @Override
    public void removed() {
        releasePreviewTexture();
        super.removed();
    }

    @Override
    public void onClose() {
        releasePreviewTexture();
        minecraft.setScreen(parent);
    }
}
