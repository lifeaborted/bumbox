// src/main/java/com/customdiscs/ui/AuthScreen.java
package com.customdiscs.ui;

import com.customdiscs.data.TokenStore;
import com.customdiscs.services.LocalOAuthServer;
import com.customdiscs.services.VkAuthClient;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

public class AuthScreen extends Screen {
    private static final String YANDEX_CLIENT_ID = "23cabbbdc6cd418abb4b39c32c41195d";

    private final Screen parent;
    private TokenStore tokens;

    private EditBox vkLoginBox;
    private EditBox vkPassBox;
    private EditBox vkExtraBox;
    private Button vkLoginBtn;
    private Button openCaptchaBtn;
    private Button yandexLoginBtn;

    private String pendingCaptchaSid = "";
    private String pendingCaptchaUrl = "";
    private boolean waiting2FA = false;
    private String statusText = "Токены хранятся локально в config/customdiscs_secrets.json";

    public AuthScreen(Screen parent) {
        super(Component.literal("Аккаунты музыкальных сервисов"));
        this.parent = parent;
        this.tokens = TokenStore.load();
    }

    @Override
    protected void init() {
        int cx = width / 2;
        int y = 36;

        vkLoginBox = new EditBox(font, cx - 110, y + 14, 220, 18, Component.literal("Логин VK"));
        vkLoginBox.setHint(Component.literal("Телефон или email VK"));
        addRenderableWidget(vkLoginBox);

        vkPassBox = new EditBox(font, cx - 110, y + 36, 220, 18, Component.literal("Пароль VK"));
        vkPassBox.setHint(Component.literal("Пароль"));
        vkPassBox.setFormatter((text, idx) -> FormattedCharSequence.forward("*".repeat(text.length()), Style.EMPTY));
        addRenderableWidget(vkPassBox);

        vkExtraBox = new EditBox(font, cx - 110, y + 58, 136, 18, Component.literal("Код"));
        vkExtraBox.setVisible(false);
        addRenderableWidget(vkExtraBox);

        openCaptchaBtn = Button.builder(Component.literal("Капча"), btn -> {
            if (!pendingCaptchaUrl.isBlank()) Util.getPlatform().openUri(pendingCaptchaUrl);
        }).bounds(cx + 30, y + 57, 80, 20).build();
        openCaptchaBtn.visible = false;
        addRenderableWidget(openCaptchaBtn);

        vkLoginBtn = Button.builder(Component.literal("Войти в VK"), btn -> submitVkLogin())
            .bounds(cx - 110, y + 82, 108, 20).build();
        addRenderableWidget(vkLoginBtn);

        addRenderableWidget(Button.builder(Component.literal("Выйти VK"), btn -> {
            saveTokens(tokens.withVk("", "", ""));
            statusText = "Токен VK удалён";
        }).bounds(cx + 2, y + 82, 108, 20).build());

        int yaY = y + 124;
        yandexLoginBtn = Button.builder(Component.literal("Войти в Яндекс (браузер)"), btn -> startYandexOAuth())
            .bounds(cx - 110, yaY + 14, 148, 20).build();
        addRenderableWidget(yandexLoginBtn);

        addRenderableWidget(Button.builder(Component.literal("Выйти"), btn -> {
            saveTokens(tokens.withYandex(""));
            statusText = "Токен Яндекса удалён";
        }).bounds(cx + 42, yaY + 14, 68, 20).build());

        addRenderableWidget(Button.builder(Component.literal("Готово"), btn -> onClose())
            .bounds(cx - 50, height - 28, 100, 20).build());
    }

    private void submitVkLogin() {
        String login = vkLoginBox.getValue().trim();
        String pass = vkPassBox.getValue();
        if (login.isBlank() || pass.isBlank()) {
            statusText = "Введите логин и пароль VK";
            return;
        }
        String code = waiting2FA ? vkExtraBox.getValue() : "";
        String capKey = !pendingCaptchaSid.isBlank() ? vkExtraBox.getValue() : "";

        vkLoginBtn.active = false;
        statusText = "Авторизация VK...";

        Thread.ofVirtual().start(() -> {
            VkAuthClient.AuthResult res = VkAuthClient.login(login, pass, code, pendingCaptchaSid, capKey);
            minecraft.execute(() -> {
                vkLoginBtn.active = true;
                switch (res) {
                    case VkAuthClient.AuthResult.Success s -> {
                        saveTokens(tokens.withVk(s.accessToken(), s.secret(), s.userId()));
                        waiting2FA = false;
                        pendingCaptchaSid = "";
                        vkExtraBox.setVisible(false);
                        openCaptchaBtn.visible = false;
                        vkPassBox.setValue("");
                        statusText = "VK подключён (ID " + s.userId() + ")";
                    }
                    case VkAuthClient.AuthResult.Need2FA n -> {
                        waiting2FA = true;
                        pendingCaptchaSid = "";
                        vkExtraBox.setValue("");
                        vkExtraBox.setHint(Component.literal("Код 2FA"));
                        vkExtraBox.setVisible(true);
                        openCaptchaBtn.visible = false;
                        statusText = "Нужен код 2FA (" + n.validationType() + " " + n.phoneMask() + ")";
                    }
                    case VkAuthClient.AuthResult.NeedCaptcha c -> {
                        waiting2FA = false;
                        pendingCaptchaSid = c.captchaSid();
                        pendingCaptchaUrl = c.captchaImgUrl();
                        vkExtraBox.setValue("");
                        vkExtraBox.setHint(Component.literal("Текст с капчи"));
                        vkExtraBox.setVisible(true);
                        openCaptchaBtn.visible = true;
                        statusText = "Нажмите «Капча» и введите символы";
                    }
                    case VkAuthClient.AuthResult.Error e -> statusText = "Ошибка VK: " + e.message();
                }
            });
        });
    }

    private void startYandexOAuth() {
        yandexLoginBtn.active = false;
        statusText = "Открыт браузер, ждём подтверждения Яндекса...";
        try {
            LocalOAuthServer.awaitYandexToken(YANDEX_CLIENT_ID).whenComplete((token, err) -> minecraft.execute(() -> {
                yandexLoginBtn.active = true;
                if (err != null || token == null || token.isBlank()) {
                    statusText = "Авторизация Яндекса отменена";
                } else {
                    saveTokens(tokens.withYandex(token));
                    statusText = "Яндекс Музыка подключена";
                }
            }));
        } catch (Exception e) {
            yandexLoginBtn.active = true;
            statusText = "Не удалось запустить OAuth-сервер: " + e.getMessage();
        }
    }

    private void saveTokens(TokenStore updated) {
        this.tokens = updated;
        try { updated.save(); } catch (Exception e) { statusText = "Ошибка записи config: " + e.getMessage(); }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        // В 1.21.1 super.render() сам рисует фон/блюр — повторный вызов renderBackground не нужен
        super.render(g, mouseX, mouseY, partialTick);

        int cx = width / 2;
        g.drawCenteredString(font, title, cx, 14, 0xFFFFFF);

        String vkState = tokens.hasVk() ? "подключён" : "не выполнен";
        g.drawString(font, "VK Музыка (" + vkState + ")", cx - 110, 38, tokens.hasVk() ? 0x55FF55 : 0xCCCCCC);

        String yaState = tokens.hasYandex() ? "подключён" : "не выполнен";
        g.drawString(font, "Яндекс Музыка (" + yaState + ")", cx - 110, 162, tokens.hasYandex() ? 0x55FF55 : 0xCCCCCC);

        g.drawCenteredString(font, statusText, cx, height - 44, 0xFFFFAA);
    }

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }
}
