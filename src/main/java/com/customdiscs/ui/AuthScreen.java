// src/main/java/com/customdiscs/ui/AuthScreen.java
package com.customdiscs.ui;

import com.customdiscs.data.TokenStore;
import com.customdiscs.services.VkAuthClient;
import com.customdiscs.services.VkDeviceProfile;
import com.customdiscs.services.WebViewAuthLauncher;
import com.customdiscs.services.YandexAuthHelper;
import com.customdiscs.services.YouTubeExtractor;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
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
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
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
    private Button vkQrBtn;
    private Button vkHostApplyBtn;
    private Button yandexApplyBtn;
    private Button openCaptchaBtn;

    private VkAuthClient.LoginSession loginSession;
    private VkStep vkStep = VkStep.IDLE;
    private String captchaRedirectUri = "";

    private final AtomicInteger qrGeneration = new AtomicInteger(0);
    private ResourceLocation previewTextureId;
    private String previewCaption = "";
    private String previewLabel = "QR VK";
    private String statusText = "Токены хранятся локально в config/customdiscs_secrets.json";

    public AuthScreen(Screen parent) {
        super(Component.literal("Аккаунты музыкальных сервисов"));
        this.parent = parent;
        this.tokens = TokenStore.load();
    }

    @Override
    protected void init() {
        int left = width / 2 - 186;
        int colW = 246;
        int vkY = 24;

        // --- VK: Логин + пароль + 2FA/капча ---
        vkLoginBox = new EditBox(font, left, vkY + 11, 121, 16, Component.literal("VK login"));
        vkLoginBox.setMaxLength(128);
        vkLoginBox.setHint(Component.literal("Телефон или email"));
        addRenderableWidget(vkLoginBox);

        vkPassBox = new EditBox(font, left + 125, vkY + 11, 121, 16, Component.literal("VK password"));
        vkPassBox.setMaxLength(128);
        vkPassBox.setHint(Component.literal("Пароль (необяз.)"));
        vkPassBox.setFormatter((s, pos) -> FormattedCharSequence.forward("*".repeat(s.length()), Style.EMPTY));
        addRenderableWidget(vkPassBox);

        vkCodeBox = new EditBox(font, left, vkY + 31, 100, 16, Component.literal("2FA/Captcha"));
        vkCodeBox.setMaxLength(64);
        vkCodeBox.setHint(Component.literal("Код 2FA / капча"));
        addRenderableWidget(vkCodeBox);

        vkLoginBtn = addRenderableWidget(Button.builder(Component.literal("Войти"), btn -> submitVkLogin())
            .bounds(left + 104, vkY + 30, 56, 18).build());

        vkQrBtn = addRenderableWidget(Button.builder(Component.literal("QR"), btn -> startVkQr())
            .bounds(left + 163, vkY + 30, 38, 18).build());

        addRenderableWidget(Button.builder(Component.literal("Выйти"), btn -> {
            stopQrPolling();
            resetVkLoginState();
            saveTokens(tokens.withVk("", "", "", tokens.vkDeviceId(), "", "", 0L));
            statusText = "Токен VK удалён";
        }).bounds(left + 204, vkY + 30, 42, 18).build());

        // --- VK: VKHost (vk.com, ID 6287487) + WebView2 ---
        addRenderableWidget(Button.builder(Component.literal("Web"), btn -> launchWebView("vk"))
            .bounds(left, vkY + 51, 34, 18).build());

        addRenderableWidget(Button.builder(Component.literal("VKHost"), btn ->
            Util.getPlatform().openUri(VkDeviceProfile.VK_HOST_URL))
            .bounds(left + 36, vkY + 51, 44, 18).build());

        vkHostBox = new EditBox(font, left + 83, vkY + 52, 129, 16, Component.literal("VKHost URL"));
        vkHostBox.setMaxLength(1024);
        vkHostBox.setHint(Component.literal("vkhost (6287487)"));
        addRenderableWidget(vkHostBox);

        vkHostApplyBtn = addRenderableWidget(Button.builder(Component.literal("OK"), btn -> applyVkHost())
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

        // Кнопка открытия капчи в браузере (под превью справа, видна только при капче)
        int qrX = left + colW + 14;
        int qrY = 38;
        openCaptchaBtn = addRenderableWidget(Button.builder(Component.literal("Открыть капчу"), btn -> {
            if (!captchaRedirectUri.isEmpty()) Util.getPlatform().openUri(captchaRedirectUri);
        }).bounds(qrX - 4, qrY + QR_SIZE + 22, QR_SIZE + 8, 18).build());
        openCaptchaBtn.visible = !captchaRedirectUri.isEmpty();

        addRenderableWidget(Button.builder(Component.literal("Готово"), btn -> onClose())
            .bounds(width / 2 - 50, height - 24, 100, 18).build());
    }

    private void resetVkLoginState() {
        loginSession = null;
        vkStep = VkStep.IDLE;
        captchaRedirectUri = "";
        if (openCaptchaBtn != null) openCaptchaBtn.visible = false;
        if (vkLoginBtn != null) {
            vkLoginBtn.active = true;
            vkLoginBtn.setMessage(Component.literal("Войти"));
        }
        if (vkCodeBox != null) vkCodeBox.setValue("");
        previewLabel = "QR VK";
        previewCaption = "";
        releasePreviewTexture();
    }

    private void submitVkLogin() {
        stopQrPolling();
        String deviceId = tokens.ensureVkDeviceId();
        if (tokens.vkDeviceId().isBlank()) {
            saveTokens(tokens.withVkDeviceId(deviceId));
        }

        if (vkStep == VkStep.IDLE || loginSession == null) {
            String login = vkLoginBox.getValue().trim();
            String pass = vkPassBox.getValue();
            if (login.isEmpty()) {
                statusText = "Введите телефон или email VK";
                return;
            }
            loginSession = new VkAuthClient.LoginSession(deviceId, tokens.vkTrustedHash());
            vkLoginBtn.active = false;
            statusText = "Проверка учётной записи VK...";
            final VkAuthClient.LoginSession sess = loginSession;
            Thread.ofVirtual().start(() -> handleVkLoginResult(sess, VkAuthClient.startLogin(sess, login, pass)));
            return;
        }

        final VkAuthClient.LoginSession sess = loginSession;
        vkLoginBtn.active = false;
        switch (vkStep) {
            case PASSWORD -> {
                String pass = vkPassBox.getValue();
                if (pass.isEmpty()) {
                    vkLoginBtn.active = true;
                    statusText = "Введите пароль VK";
                    return;
                }
                statusText = "Отправка пароля VK...";
                Thread.ofVirtual().start(() -> handleVkLoginResult(sess, VkAuthClient.submitPassword(sess, pass)));
            }
            case CODE -> {
                String code = vkCodeBox.getValue().trim();
                if (code.isEmpty()) {
                    vkLoginBtn.active = true;
                    statusText = "Введите код подтверждения (2FA / SMS / push)";
                    return;
                }
                statusText = "Проверка кода VK...";
                Thread.ofVirtual().start(() -> handleVkLoginResult(sess, VkAuthClient.submitCode(sess, code)));
            }
            case CAPTCHA -> {
                String key = vkCodeBox.getValue().trim();
                if (key.isEmpty()) {
                    vkLoginBtn.active = true;
                    statusText = "Введите текст с картинки капчи";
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
            switch (result) {
                case VkAuthClient.LoginResult.PasswordRequired p -> {
                    vkStep = VkStep.PASSWORD;
                    vkLoginBtn.setMessage(Component.literal("Далее"));
                    captchaRedirectUri = "";
                    openCaptchaBtn.visible = false;
                    statusText = "Введите пароль VK и нажмите «Далее»";
                }
                case VkAuthClient.LoginResult.CodeRequired c -> {
                    vkStep = VkStep.CODE;
                    vkCodeBox.setValue("");
                    vkLoginBtn.setMessage(Component.literal("Отпр."));
                    captchaRedirectUri = "";
                    openCaptchaBtn.visible = false;
                    String hint = c.phoneMask().isEmpty() ? c.verificationMethod() : c.phoneMask();
                    statusText = "Требуется код подтверждения (" + hint + ") — введите в поле 2FA";
                }
                case VkAuthClient.LoginResult.CaptchaRequired cap -> {
                    vkStep = VkStep.CAPTCHA;
                    vkCodeBox.setValue("");
                    vkLoginBtn.setMessage(Component.literal("Отпр."));
                    captchaRedirectUri = cap.redirectUri();
                    openCaptchaBtn.visible = !captchaRedirectUri.isEmpty();
                    previewLabel = "Капча VK";
                    previewCaption = "Введите текст с фото";
                    statusText = "VK запросил капчу — введите её в поле 2FA/капча";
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
                        sess.deviceId, b.trustedHash(), "native", b.expiresAt()
                    ));
                    statusText = b.secret().isEmpty()
                        ? "VK подключён (ID " + b.userId() + ")"
                        : "VK подключён с автопродлением (ID " + b.userId() + ")";
                }
                case VkAuthClient.LoginResult.Error err -> {
                    resetVkLoginState();
                    statusText = err.message();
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

    private void startVkQr() {
        resetVkLoginState();
        int gen = qrGeneration.incrementAndGet();
        vkQrBtn.active = false;
        previewLabel = "QR VK";
        previewCaption = "Запрос QR...";
        statusText = "Подключение к VK (Android client_id 2274003)...";

        String deviceId = tokens.ensureVkDeviceId();
        if (tokens.vkDeviceId().isBlank()) {
            saveTokens(tokens.withVkDeviceId(deviceId));
        }

        Thread.ofVirtual().start(() -> {
            try {
                VkAuthClient.QrSession session = VkAuthClient.startQrAuth(deviceId);
                NativeImage qrImg = renderQrImage(session.authUrl());
                minecraft.execute(() -> {
                    if (gen != qrGeneration.get()) {
                        qrImg.close();
                        return;
                    }
                    releasePreviewTexture();
                    previewTextureId = minecraft.getTextureManager().register("customdiscs_vk_qr", new DynamicTexture(qrImg));
                    vkQrBtn.active = true;
                    previewCaption = "Сканируйте в VK";
                    statusText = "Отсканируйте QR в приложении VK на телефоне";
                });

                long deadlineMs = System.currentTimeMillis() + Math.max(60, session.expiresInSec()) * 1000L;
                while (gen == qrGeneration.get() && System.currentTimeMillis() < deadlineMs) {
                    Thread.sleep(2000L);
                    if (gen != qrGeneration.get()) return;
                    VkAuthClient.QrPollResult poll = VkAuthClient.pollQrAuth(session, deviceId);
                    switch (poll) {
                        case VkAuthClient.QrPollResult.Pending p -> {}
                        case VkAuthClient.QrPollResult.Scanned s -> minecraft.execute(() -> {
                            if (gen != qrGeneration.get()) return;
                            previewCaption = "Подтвердите в VK";
                            statusText = "QR отсканирован — подтвердите вход на телефоне";
                        });
                        case VkAuthClient.QrPollResult.Success ok -> {
                            var b = ok.bundle();
                            minecraft.execute(() -> {
                                if (gen != qrGeneration.get()) return;
                                stopQrPolling();
                                saveTokens(tokens.withVk(
                                    b.accessToken(), b.secret(), b.userId(),
                                    deviceId, b.trustedHash(), "qr", b.expiresAt()
                                ));
                                previewCaption = "Успешно!";
                                statusText = b.secret().isEmpty()
                                    ? "VK подключён (ID " + b.userId() + ")"
                                    : "VK подключён с автопродлением (ID " + b.userId() + ")";
                            });
                            return;
                        }
                        case VkAuthClient.QrPollResult.Expired ex -> {
                            minecraft.execute(() -> {
                                if (gen != qrGeneration.get()) return;
                                stopQrPolling();
                                previewCaption = "Истёк";
                                statusText = ex.reason();
                            });
                            return;
                        }
                        case VkAuthClient.QrPollResult.Error err -> {
                            minecraft.execute(() -> {
                                if (gen != qrGeneration.get()) return;
                                stopQrPolling();
                                previewCaption = "Ошибка";
                                statusText = "VK QR: " + err.message();
                            });
                            return;
                        }
                    }
                }
                if (gen == qrGeneration.get()) {
                    minecraft.execute(() -> {
                        stopQrPolling();
                        previewCaption = "Истёк";
                        statusText = "Время действия QR-кода истекло";
                    });
                }
            } catch (Exception e) {
                minecraft.execute(() -> {
                    if (gen != qrGeneration.get()) return;
                    vkQrBtn.active = true;
                    previewCaption = "Ошибка";
                    statusText = "Ошибка VK QR: " + e.getMessage();
                });
            }
        });
    }

    private void launchWebView(String mode) {
        if (!WebViewAuthLauncher.isAvailable()) {
            statusText = "AuthHelper.exe (WebView2) не найден — используйте браузер и вставку URL";
            return;
        }
        statusText = "Открыто окно WebView2 (" + mode.toUpperCase(java.util.Locale.ROOT) + ")…";
        Thread.ofVirtual().start(() -> {
            try {
                String result = WebViewAuthLauncher.runAuth(mode);
                minecraft.execute(() -> {
                    switch (mode) {
                        case "vk" -> {
                            vkHostBox.setValue(result);
                            applyVkHost();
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

    private void applyVkHost() {
        String raw = vkHostBox.getValue().trim();
        VkAuthClient.ParsedVkHost parsed = VkAuthClient.parseVkHostInput(raw);
        if (parsed == null) {
            statusText = "Не найден access_token в ссылке/строке VKHost";
            return;
        }
        vkHostApplyBtn.active = false;
        statusText = "Проверка токена VK...";
        String deviceId = tokens.ensureVkDeviceId();

        Thread.ofVirtual().start(() -> {
            String secret = parsed.secret();
            if (secret.isEmpty()) {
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
                    deviceId, tokens.vkTrustedHash(), "vkhost", parsed.expiresAt()
                ));
                vkHostBox.setValue("");
                statusText = finalSecret.isEmpty()
                    ? "VK подключён (ID " + userId + ", токен без refresh)"
                    : "VK подключён с автопродлением (ID " + userId + ")";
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

    private static NativeImage renderQrImage(String text) throws Exception {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.MARGIN, 1);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        BitMatrix matrix = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, QR_SIZE, QR_SIZE, hints);
        NativeImage img = new NativeImage(QR_SIZE, QR_SIZE, false);
        for (int y = 0; y < QR_SIZE; y++) {
            for (int x = 0; x < QR_SIZE; x++) {
                img.setPixelRGBA(x, y, matrix.get(x, y) ? 0xFF000000 : 0xFFFFFFFF);
            }
        }
        return img;
    }

    private void stopQrPolling() {
        qrGeneration.incrementAndGet();
        if (vkStep != VkStep.CAPTCHA) {
            releasePreviewTexture();
        }
        if (vkQrBtn != null) vkQrBtn.active = true;
    }

    private void releasePreviewTexture() {
        if (previewTextureId != null) {
            minecraft.getTextureManager().release(previewTextureId);
            previewTextureId = null;
        }
    }

    private void saveTokens(TokenStore updated) {
        this.tokens = updated;
        try {
            updated.save();
        } catch (Exception e) {
            statusText = "Ошибка записи config: " + e.getMessage();
        }
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.renderBackground(g, mouseX, mouseY, partialTick);
        int panelW = 388;
        int panelH = Math.min(height - 12, 242);
        int px = width / 2 - panelW / 2;
        int py = 4;
        ModUiTheme.drawPanel(g, px, py, panelW, panelH);
        ModUiTheme.drawHeaderAccent(g, px + 6, py + 6, 10, ModUiTheme.ACCENT);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);

        int left = width / 2 - 186;
        int qrX = left + 260;
        int qrY = 38;

        g.drawCenteredString(font, title, width / 2, 8, ModUiTheme.TEXT);

        String vkState;
        int vkColor;
        if (tokens.hasVk()) {
            if (tokens.isVkExpired() && !tokens.canRefreshVk()) {
                vkState = "токен истёк";
                vkColor = ModUiTheme.WARN;
            } else {
                String suffix = tokens.canRefreshVk() ? ", автопродл." : "";
                if (tokens.vkExpiresAt() > 0 && !tokens.canRefreshVk()) {
                    long leftHours = Math.max(0, (tokens.vkExpiresAt() - Instant.now().getEpochSecond()) / 3600L);
                    suffix = ", ~" + leftHours + " ч";
                }
                vkState = "ID " + (tokens.vkUserId().isEmpty() ? "?" : tokens.vkUserId()) + suffix;
                vkColor = ModUiTheme.ACCENT;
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
            tokens.hasYandex() ? ModUiTheme.ACCENT : ModUiTheme.MUTED, false);

        String ytState = tokens.hasYoutubeCookies() ? "cookies заданы" : "гость (VisionOS)";
        g.drawString(font, "YouTube (" + ytState + ")", left, 158,
            tokens.hasYoutubeCookies() ? ModUiTheme.ACCENT : ModUiTheme.MUTED, false);

        String scState = tokens.hasSoundcloudProfile() ? tokens.soundcloudProfile() : "не задан";
        g.drawString(font, "SoundCloud (" + scState + ")", left, 192,
            tokens.hasSoundcloudProfile() ? ModUiTheme.ACCENT : ModUiTheme.MUTED, false);

        // Панель QR-кода / капчи справа в едином стиле
        ModUiTheme.drawWell(g, qrX - 4, qrY - 4, QR_SIZE + 8, QR_SIZE + 24);
        if (previewTextureId != null) {
            g.blit(previewTextureId, qrX, qrY, QR_SIZE, QR_SIZE, 0, 0, QR_SIZE, QR_SIZE, QR_SIZE, QR_SIZE);
        } else {
            g.drawCenteredString(font, previewLabel, qrX + QR_SIZE / 2, qrY + QR_SIZE / 2 - 4, ModUiTheme.MUTED);
        }
        if (!previewCaption.isEmpty()) {
            String clippedCap = font.width(previewCaption) > QR_SIZE + 2
                ? font.plainSubstrByWidth(previewCaption, QR_SIZE - 4) + "…" : previewCaption;
            g.drawCenteredString(font, clippedCap, qrX + QR_SIZE / 2, qrY + QR_SIZE + 6, ModUiTheme.BRASS);
        }

        String clipped = font.width(statusText) > width - 20
            ? font.plainSubstrByWidth(statusText, width - 28) + "…" : statusText;
        g.drawCenteredString(font, clipped, width / 2, height - 36, ModUiTheme.BRASS);
    }

    @Override
    public void removed() {
        stopQrPolling();
        releasePreviewTexture();
        super.removed();
    }

    @Override
    public void onClose() {
        stopQrPolling();
        releasePreviewTexture();
        minecraft.setScreen(parent);
    }
}
