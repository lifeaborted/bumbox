// src/main/java/com/customdiscs/ui/AuthScreen.java
package com.customdiscs.ui;

import com.customdiscs.data.TokenStore;
import com.customdiscs.services.VkAuthClient;
import com.customdiscs.services.VkDeviceProfile;
import com.customdiscs.services.YandexAuthHelper;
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
import net.minecraft.resources.ResourceLocation;

import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public class AuthScreen extends Screen {
    private static final int QR_SIZE = 96;

    private final Screen parent;
    private TokenStore tokens;

    private EditBox vkHostBox;
    private EditBox yandexBox;
    private EditBox youtubeCookiesBox;

    private Button vkQrBtn;
    private Button vkHostApplyBtn;
    private Button yandexApplyBtn;

    private final AtomicInteger qrGeneration = new AtomicInteger(0);
    private ResourceLocation qrTextureId;
    private String qrStatus = "";
    private String statusText = "Токены хранятся локально в config/customdiscs_secrets.json";

    public AuthScreen(Screen parent) {
        super(Component.literal("Аккаунты музыкальных сервисов"));
        this.parent = parent;
        this.tokens = TokenStore.load();
    }

    @Override
    protected void init() {
        int left = width / 2 - 155;
        int colW = 200;

        // --- VK ---
        int vkY = 30;
        vkQrBtn = addRenderableWidget(Button.builder(Component.literal("QR-код (Android)"), btn -> startVkQr())
            .bounds(left, vkY + 12, 98, 18).build());
        addRenderableWidget(Button.builder(Component.literal("VKHost"), btn ->
            Util.getPlatform().openUri(VkDeviceProfile.VK_HOST_URL))
            .bounds(left + 102, vkY + 12, 50, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Выйти"), btn -> {
            stopQrPolling();
            saveTokens(tokens.withVk("", "", "", tokens.vkDeviceId(), "", "", 0L));
            statusText = "Токен VK удалён";
        }).bounds(left + 156, vkY + 12, 44, 18).build());

        vkHostBox = new EditBox(font, left, vkY + 34, 146, 16, Component.literal("VKHost URL"));
        vkHostBox.setMaxLength(1024);
        vkHostBox.setHint(Component.literal("URL с vkhost (VK Admin 6121396)"));
        addRenderableWidget(vkHostBox);

        vkHostApplyBtn = addRenderableWidget(Button.builder(Component.literal("Применить"), btn -> applyVkHost())
            .bounds(left + 150, vkY + 33, 50, 18).build());

        // --- Yandex ---
        int yaY = vkY + 62;
        addRenderableWidget(Button.builder(Component.literal("Открыть Яндекс"), btn ->
            Util.getPlatform().openUri(YandexAuthHelper.AUTHORIZE_URL))
            .bounds(left, yaY + 12, 130, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Выйти"), btn -> {
            saveTokens(tokens.withYandex("", ""));
            statusText = "Токен Яндекса удалён";
        }).bounds(left + 134, yaY + 12, 66, 18).build());

        yandexBox = new EditBox(font, left, yaY + 34, 146, 16, Component.literal("Yandex URL"));
        yandexBox.setMaxLength(1024);
        yandexBox.setHint(Component.literal("URL после входа или токен"));
        addRenderableWidget(yandexBox);

        yandexApplyBtn = addRenderableWidget(Button.builder(Component.literal("Применить"), btn -> applyYandex())
            .bounds(left + 150, yaY + 33, 50, 18).build());

        // --- YouTube cookies (optional) ---
        int ytY = yaY + 62;
        youtubeCookiesBox = new EditBox(font, left, ytY + 12, colW, 16, Component.literal("YouTube cookies"));
        youtubeCookiesBox.setMaxLength(8192);
        youtubeCookiesBox.setHint(Component.literal("Cookie (необязательно, для 18+)"));
        if (tokens.hasYoutubeCookies()) {
            youtubeCookiesBox.setValue(tokens.youtubeCookies());
        }
        addRenderableWidget(youtubeCookiesBox);

        addRenderableWidget(Button.builder(Component.literal("Сохранить YT"), btn -> {
            String cookies = youtubeCookiesBox.getValue().trim();
            saveTokens(tokens.withYoutubeCookies(cookies));
            statusText = cookies.isEmpty() ? "Cookies YouTube очищены" : "Cookies YouTube сохранены";
        }).bounds(left, ytY + 32, 98, 18).build());

        addRenderableWidget(Button.builder(Component.literal("Сбросить YT"), btn -> {
            youtubeCookiesBox.setValue("");
            saveTokens(tokens.withYoutubeCookies(""));
            statusText = "Cookies YouTube удалены";
        }).bounds(left + 102, ytY + 32, 98, 18).build());

        addRenderableWidget(Button.builder(Component.literal("Готово"), btn -> onClose())
            .bounds(width / 2 - 50, height - 26, 100, 20).build());
    }

    private void startVkQr() {
        int gen = qrGeneration.incrementAndGet();
        vkQrBtn.active = false;
        qrStatus = "Запрос QR...";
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
                    releaseQrTexture();
                    qrTextureId = minecraft.getTextureManager().register("customdiscs_vk_qr", new DynamicTexture(qrImg));
                    vkQrBtn.active = true;
                    qrStatus = "Сканируйте камерой VK";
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
                            qrStatus = "Подтвердите на телефоне";
                            statusText = "QR отсканирован — подтвердите вход в VK";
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
                                qrStatus = "Успешно!";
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
                                qrStatus = "Истёк";
                                statusText = ex.reason();
                            });
                            return;
                        }
                        case VkAuthClient.QrPollResult.Error err -> {
                            minecraft.execute(() -> {
                                if (gen != qrGeneration.get()) return;
                                qrStatus = "Ошибка";
                                statusText = "VK QR: " + err.message();
                            });
                            return;
                        }
                    }
                }
                if (gen == qrGeneration.get()) {
                    minecraft.execute(() -> {
                        stopQrPolling();
                        qrStatus = "Истёк";
                        statusText = "Время действия QR-кода истекло";
                    });
                }
            } catch (Exception e) {
                minecraft.execute(() -> {
                    if (gen != qrGeneration.get()) return;
                    vkQrBtn.active = true;
                    qrStatus = "Ошибка";
                    statusText = "Ошибка VK QR: " + e.getMessage();
                });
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
        releaseQrTexture();
        if (vkQrBtn != null) vkQrBtn.active = true;
    }

    private void releaseQrTexture() {
        if (qrTextureId != null) {
            minecraft.getTextureManager().release(qrTextureId);
            qrTextureId = null;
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
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);

        int left = width / 2 - 155;
        int qrX = left + 214;
        int qrY = 44;

        g.drawCenteredString(font, title, width / 2, 12, 0xFFFFFF);

        String vkState;
        int vkColor;
        if (tokens.hasVk()) {
            if (tokens.isVkExpired() && !tokens.canRefreshVk()) {
                vkState = "токен истёк";
                vkColor = 0xFFAA55;
            } else {
                String suffix = tokens.canRefreshVk() ? ", автопродл." : "";
                if (tokens.vkExpiresAt() > 0 && !tokens.canRefreshVk()) {
                    long leftHours = Math.max(0, (tokens.vkExpiresAt() - Instant.now().getEpochSecond()) / 3600L);
                    suffix = ", ~" + leftHours + " ч";
                }
                vkState = "ID " + (tokens.vkUserId().isEmpty() ? "?" : tokens.vkUserId()) + suffix;
                vkColor = 0x55FF55;
            }
        } else {
            vkState = "не выполнен";
            vkColor = 0xCCCCCC;
        }
        g.drawString(font, "VK Музыка (" + vkState + ")", left, 30, vkColor, false);

        String yaState = tokens.hasYandex()
            ? (tokens.yandexUserId().isEmpty() ? "подключён" : "UID " + tokens.yandexUserId())
            : "не выполнен";
        g.drawString(font, "Яндекс Музыка (" + yaState + ")", left, 92,
            tokens.hasYandex() ? 0x55FF55 : 0xCCCCCC, false);

        String ytState = tokens.hasYoutubeCookies() ? "cookies заданы" : "гость (VisionOS)";
        g.drawString(font, "YouTube (" + ytState + ")", left, 154,
            tokens.hasYoutubeCookies() ? 0x55FF55 : 0xCCCCCC, false);

        // Панель QR-кода справа
        g.fill(qrX - 4, qrY - 4, qrX + QR_SIZE + 4, qrY + QR_SIZE + 20, 0xAA101824);
        g.renderOutline(qrX - 4, qrY - 4, QR_SIZE + 8, QR_SIZE + 24, 0xFF3E566E);
        if (qrTextureId != null) {
            g.blit(qrTextureId, qrX, qrY, QR_SIZE, QR_SIZE, 0, 0, QR_SIZE, QR_SIZE, QR_SIZE, QR_SIZE);
        } else {
            g.drawCenteredString(font, "QR VK", qrX + QR_SIZE / 2, qrY + QR_SIZE / 2 - 4, 0xFF8CA6BA);
        }
        if (!qrStatus.isEmpty()) {
            String clippedQr = font.width(qrStatus) > QR_SIZE + 2
                ? font.plainSubstrByWidth(qrStatus, QR_SIZE - 4) + "…" : qrStatus;
            g.drawCenteredString(font, clippedQr, qrX + QR_SIZE / 2, qrY + QR_SIZE + 6, 0xFFFFDD88);
        }

        String clipped = font.width(statusText) > width - 20
            ? font.plainSubstrByWidth(statusText, width - 28) + "…" : statusText;
        g.drawCenteredString(font, clipped, width / 2, height - 42, 0xFFFFAA);
    }

    @Override
    public void removed() {
        stopQrPolling();
        super.removed();
    }

    @Override
    public void onClose() {
        stopQrPolling();
        minecraft.setScreen(parent);
    }
}
