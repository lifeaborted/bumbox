// src/main/java/com/customdiscs/ui/DiscRecorderScreen.java
package com.customdiscs.ui;

import com.customdiscs.audio.AudioNormalizer;
import com.customdiscs.audio.ImaAdpcmCodec;
import com.customdiscs.audio.PureJavaAudioDecoder;
import com.customdiscs.block.DiscRecorderMenu;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.data.TokenStore;
import com.customdiscs.network.DiscNetworking;
import com.customdiscs.services.TrackProviders;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.MessageDigest;
import java.util.HexFormat;

public class DiscRecorderScreen extends AbstractContainerScreen<DiscRecorderMenu> {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private EditBox urlBox;
    private Button recordButton;
    private Button clearButton;
    private volatile String statusText = "Вставьте чистую пластинку и ссылку";
    private volatile float progress = 0f;
    private volatile boolean busy = false;

    public DiscRecorderScreen(DiscRecorderMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        this.imageWidth = 176;
        this.imageHeight = 166;
    }

    @Override
    protected void init() {
        super.init();
        int x = leftPos, y = topPos;

        urlBox = new EditBox(font, x + 34, y + 20, 134, 16, Component.literal("URL"));
        urlBox.setMaxLength(512);
        addRenderableWidget(urlBox);

        recordButton = Button.builder(Component.literal("Записать"), btn -> startRecording())
            .bounds(x + 34, y + 42, 54, 20).build();
        addRenderableWidget(recordButton);

        clearButton = Button.builder(Component.translatable("gui.customdiscs.recorder.clear"), btn -> clearDisc())
            .bounds(x + 90, y + 42, 48, 20).build();
        addRenderableWidget(clearButton);

        addRenderableWidget(Button.builder(Component.literal("Акк."),
                btn -> minecraft.setScreen(new AuthScreen(this)))
            .bounds(x + 140, y + 42, 28, 20).build());
    }

    private void clearDisc() {
        if (busy) return;
        DiscTrackData data = menu.recordedDiscData();
        if (data == null) return;
        String url = data.sourceUrl();
        if (url != null && !url.isBlank()) {
            urlBox.setValue(url);
            minecraft.keyboardHandler.setClipboard(url);
        }
        ClientPlayNetworking.send(new DiscNetworking.ClearDiscC2S());
        statusText = "Ссылка извлечена, пластинка очищена";
        progress = 0f;
    }

    private void startRecording() {
        if (busy || !menu.hasBlankOrRecordedDisc()) {
            statusText = "Положите пластинку в слот";
            return;
        }
        String url = urlBox.getValue().trim();
        if (url.isBlank()) return;

        busy = true;
        recordButton.active = false;

        Thread.ofVirtual().start(() -> {
            try {
                statusText = "1/3 Получение трека...";
                progress = 0.15f;
                var resolved = TrackProviders.resolve(url, TokenStore.load());
                if (resolved.durationSec() > DiscTrackData.MAX_DURATION_SEC) {
                    throw new IllegalArgumentException("Трек длиннее 15 минут");
                }

                statusText = "2/3 Проверка и упаковка аудио...";
                progress = 0.45f;
                PureJavaAudioDecoder.PreparedAudio prepared;
                try (var in = resolved.audioStream()) {
                    prepared = PureJavaAudioDecoder.prepareRawForStorage(in, DiscTrackData.MAX_DURATION_SEC);
                }
                byte[] payload = com.customdiscs.audio.CoverArt.attach(prepared.vkraBytes(), resolved.artwork());

                String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
                DiscCacheManager.clientCache().put(sha256, payload);

                statusText = "3/3 Загрузка на сервер...";
                int total = (payload.length + DiscNetworking.CHUNK_SIZE - 1) / DiscNetworking.CHUNK_SIZE;
                for (int i = 0; i < total; i++) {
                    int start = i * DiscNetworking.CHUNK_SIZE;
                    int len = Math.min(DiscNetworking.CHUNK_SIZE, payload.length - start);
                    byte[] slice = new byte[len];
                    System.arraycopy(payload, start, slice, 0, len);

                    final int idx = i;
                    minecraft.execute(() -> ClientPlayNetworking.send(
                        new DiscNetworking.UploadChunkC2S(sha256, idx, total, slice)
                    ));
                    progress = 0.5f + 0.5f * ((float) (i + 1) / total);
                    Thread.sleep(25);
                }

                int actualDuration = prepared.durationSec();
                DiscTrackData data = new DiscTrackData(sha256, url, resolved.source(),
                    resolved.artist(), resolved.title(), actualDuration, resolved.labelColor());

                minecraft.execute(() -> {
                    ClientPlayNetworking.send(new DiscNetworking.FinishRecordC2S(data));
                    statusText = "Готово: " + data.displayName();
                    busy = false;
                    recordButton.active = true;
                });
            } catch (Exception ex) {
                LOGGER.error("Failed to record disc from URL: {}", url, ex);
                String msg = ex.getMessage() != null && !ex.getMessage().isBlank()
                    ? ex.getMessage() : ex.getClass().getSimpleName();
                minecraft.execute(() -> {
                    statusText = "Ошибка: " + msg;
                    progress = 0f;
                    busy = false;
                    recordButton.active = true;
                });
            }
        });
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        g.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, 0xFFC6C6C6);
        g.renderOutline(leftPos, topPos, imageWidth, imageHeight, 0xFF373737);
        // Слот под пластинку
        g.fill(leftPos + 8, topPos + 19, leftPos + 26, topPos + 37, 0xFF8B8B8B);
        // Полоска прогресса
        int barX = leftPos + 8, barY = topPos + 65, barW = 160;
        g.fill(barX, barY, barX + barW, barY + 5, 0xFF555555);
        g.fill(barX, barY, barX + (int) (barW * progress), barY + 5, 0xFF47B881);
        // Сетка инвентаря игрока и хотбара
        for (int r = 0; r < 3; r++)
            for (int c = 0; c < 9; c++)
                g.fill(leftPos + 7 + c * 18, topPos + 83 + r * 18, leftPos + 25 + c * 18, topPos + 101 + r * 18, 0xFF8B8B8B);
        for (int c = 0; c < 9; c++)
            g.fill(leftPos + 7 + c * 18, topPos + 141, leftPos + 25 + c * 18, topPos + 159, 0xFF8B8B8B);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (clearButton != null) {
            clearButton.active = !busy && menu.recordedDiscData() != null;
        }
        super.render(g, mouseX, mouseY, partialTick);
        renderTooltip(g, mouseX, mouseY);
        if (mouseX >= leftPos + 8 && mouseX <= leftPos + 168 && mouseY >= topPos + 70 && mouseY <= topPos + 83) {
            if (font.width(statusText) > 160) {
                g.renderTooltip(font, font.split(Component.literal(statusText), 240), mouseX, mouseY);
            }
        }
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        g.drawString(font, title, 8, 6, 0x404040, false);
        int color = statusText.startsWith("Ошибка") ? 0xAA0000 : 0x404040;
        String clipped = font.width(statusText) > 160
            ? font.plainSubstrByWidth(statusText, 152) + "..."
            : statusText;
        g.drawString(font, clipped, 8, 73, color, false);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (urlBox.isFocused() && keyCode != 256) {
            return urlBox.keyPressed(keyCode, scanCode, modifiers);
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}
