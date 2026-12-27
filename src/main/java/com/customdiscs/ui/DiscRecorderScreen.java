// src/main/java/com/customdiscs/ui/DiscRecorderScreen.java
package com.customdiscs.ui;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.audio.CoverArt;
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
import java.util.List;

public class DiscRecorderScreen extends AbstractContainerScreen<DiscRecorderMenu> {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private static final int MAX_PLAYLIST_IMPORT = 20;

    private EditBox urlBox;
    private Button overwriteButton;
    private Button appendButton;
    private Button printCoverButton;
    private Button clearButton;
    private volatile String statusText = "Вставьте пластинку и ссылку (трек или плейлист)";
    private volatile float progress = 0f;
    private volatile boolean busy = false;

    public DiscRecorderScreen(DiscRecorderMenu menu, Inventory inv, Component title) {
        super(menu, inv, title);
        this.imageWidth = DiscRecorderMenu.GUI_WIDTH;
        this.imageHeight = DiscRecorderMenu.GUI_HEIGHT;
    }

    @Override
    protected void init() {
        super.init();
        int x = leftPos, y = topPos;

        urlBox = new EditBox(font, x + 34, y + 20, 166, 16, Component.literal("URL"));
        urlBox.setMaxLength(512);
        addRenderableWidget(urlBox);

        overwriteButton = Button.builder(
                Component.translatable("gui.customdiscs.recorder.overwrite"),
                btn -> startRecording(false))
            .bounds(x + 34, y + 40, 82, 18).build();
        addRenderableWidget(overwriteButton);

        appendButton = Button.builder(
                Component.translatable("gui.customdiscs.recorder.append"),
                btn -> startRecording(true))
            .bounds(x + 118, y + 40, 82, 18).build();
        addRenderableWidget(appendButton);

        printCoverButton = Button.builder(
                Component.translatable("gui.customdiscs.recorder.print_cover"),
                btn -> printCover())
            .bounds(x + 34, y + 60, 88, 18).build();
        addRenderableWidget(printCoverButton);

        clearButton = Button.builder(
                Component.translatable("gui.customdiscs.recorder.clear"),
                btn -> clearDisc())
            .bounds(x + 124, y + 60, 48, 18).build();
        addRenderableWidget(clearButton);

        addRenderableWidget(Button.builder(Component.literal("Акк."),
                btn -> minecraft.setScreen(new AuthScreen(this)))
            .bounds(x + 174, y + 60, 26, 18).build());
    }

    private void printCover() {
        if (busy) return;
        if (menu.recordedDiscData() == null) {
            statusText = "Нужна записанная пластинка";
            return;
        }
        if (!menu.hasPaper()) {
            statusText = "Положите бумагу в нижний слот";
            return;
        }
        ClientPlayNetworking.send(new DiscNetworking.PrintCoverC2S());
        statusText = "Обложка напечатана";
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

    private void startRecording(boolean appendMode) {
        if (busy || !menu.hasBlankOrRecordedDisc()) {
            statusText = "Положите пластинку в слот";
            return;
        }
        String url = urlBox.getValue().trim();
        if (url.isBlank()) return;

        int existingCount = menu.discTrackCount();
        int room = appendMode
            ? Math.max(0, CustomDiscsMod.MAX_DISC_PLAYLIST_SIZE - existingCount)
            : CustomDiscsMod.MAX_DISC_PLAYLIST_SIZE;
        if (appendMode && room <= 0) {
            statusText = "Пластинка заполнена (макс. " + CustomDiscsMod.MAX_DISC_PLAYLIST_SIZE + ")";
            return;
        }

        busy = true;
        setButtonsActive(false);

        Thread.ofVirtual().start(() -> {
            try {
                TokenStore tokens = TokenStore.load();
                int importLimit = Math.min(MAX_PLAYLIST_IMPORT, room);
                boolean looksPlaylist = TrackProviders.isPlaylistUrl(url);
                statusText = looksPlaylist ? "Раскрытие плейлиста..." : "1/3 Получение трека...";
                progress = 0.05f;

                List<String> trackUrls = TrackProviders.expandTrackUrls(url, tokens, importLimit);
                int totalTracks = trackUrls.size();
                int written = 0;
                String lastTitle = "";

                for (int tIdx = 0; tIdx < totalTracks; tIdx++) {
                    String trackUrl = trackUrls.get(tIdx);
                    String prefix = totalTracks > 1 ? ("[" + (tIdx + 1) + "/" + totalTracks + "] ") : "";
                    float baseProgress = tIdx / (float) totalTracks;
                    float span = 1.0f / totalTracks;

                    try {
                        statusText = prefix + "Загрузка метаданных...";
                        progress = baseProgress + span * 0.15f;
                        var resolved = TrackProviders.resolve(trackUrl, tokens);
                        if (resolved.durationSec() > DiscTrackData.MAX_DURATION_SEC) {
                            throw new IllegalArgumentException("Трек длиннее 15 минут");
                        }

                        statusText = prefix + "Упаковка аудио...";
                        progress = baseProgress + span * 0.45f;
                        PureJavaAudioDecoder.PreparedAudio prepared;
                        try (var in = resolved.audioStream()) {
                            prepared = PureJavaAudioDecoder.prepareRawForStorage(in, DiscTrackData.MAX_DURATION_SEC);
                        }
                        byte[] payload = CoverArt.attach(prepared.vkraBytes(), resolved.artwork());

                        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
                        DiscCacheManager.clientCache().put(sha256, payload);

                        statusText = prefix + "Отправка на сервер...";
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
                            progress = baseProgress + span * (0.5f + 0.48f * ((float) (i + 1) / total));
                            Thread.sleep(25);
                        }

                        boolean shouldAppend = appendMode || written > 0;
                        DiscTrackData data = new DiscTrackData(sha256, trackUrl, resolved.source(),
                            resolved.artist(), resolved.title(), prepared.durationSec(), resolved.labelColor());
                        minecraft.execute(() -> ClientPlayNetworking.send(
                            new DiscNetworking.FinishRecordC2S(data, shouldAppend)
                        ));
                        written++;
                        lastTitle = data.displayName();
                    } catch (Exception trackEx) {
                        if (totalTracks == 1) throw trackEx;
                        LOGGER.warn("Пропущен трек плейлиста {}: {}", trackUrl, trackEx.getMessage());
                    }
                }

                if (written == 0) {
                    throw new IllegalStateException("Не удалось записать ни одного трека");
                }

                final int doneCount = written;
                final String finalTitle = lastTitle;
                minecraft.execute(() -> {
                    progress = 1.0f;
                    statusText = doneCount == 1
                        ? ("Готово: " + finalTitle)
                        : ("Готово: записано треков — " + doneCount);
                    busy = false;
                    setButtonsActive(true);
                });
            } catch (Exception ex) {
                LOGGER.error("Failed to record disc from URL: {}", url, ex);
                String msg = ex.getMessage() != null && !ex.getMessage().isBlank()
                    ? ex.getMessage() : ex.getClass().getSimpleName();
                minecraft.execute(() -> {
                    statusText = "Ошибка: " + msg;
                    progress = 0f;
                    busy = false;
                    setButtonsActive(true);
                });
            }
        });
    }

    private void setButtonsActive(boolean active) {
        if (overwriteButton != null) overwriteButton.active = active;
        if (appendButton != null) appendButton.active = active;
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        g.fill(leftPos, topPos, leftPos + imageWidth, topPos + imageHeight, 0xFFC6C6C6);
        g.renderOutline(leftPos, topPos, imageWidth, imageHeight, 0xFF373737);
        // Слот под пластинку
        g.fill(leftPos + 8, topPos + 19, leftPos + 26, topPos + 37, 0xFF8B8B8B);
        // Слот под бумагу для обложки
        g.fill(leftPos + 8, topPos + 41, leftPos + 26, topPos + 59, 0xFF8B8B8B);
        // Полоска прогресса
        int barX = leftPos + 8, barY = topPos + 81, barW = 192;
        g.fill(barX, barY, barX + barW, barY + 5, 0xFF555555);
        g.fill(barX, barY, barX + (int) (barW * progress), barY + 5, 0xFF47B881);
        // Сетка инвентаря игрока и хотбара
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 9; c++) {
                int sx = leftPos + DiscRecorderMenu.INV_X - 1 + c * 18;
                int sy = topPos + DiscRecorderMenu.INV_Y - 1 + r * 18;
                g.fill(sx, sy, sx + 18, sy + 18, 0xFF8B8B8B);
            }
        }
        for (int c = 0; c < 9; c++) {
            int sx = leftPos + DiscRecorderMenu.INV_X - 1 + c * 18;
            int sy = topPos + DiscRecorderMenu.HOTBAR_Y - 1;
            g.fill(sx, sy, sx + 18, sy + 18, 0xFF8B8B8B);
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (clearButton != null) {
            clearButton.active = !busy && menu.recordedDiscData() != null;
        }
        if (appendButton != null) {
            appendButton.active = !busy && menu.hasBlankOrRecordedDisc();
        }
        if (printCoverButton != null) {
            printCoverButton.active = !busy && menu.recordedDiscData() != null && menu.hasPaper();
        }
        super.render(g, mouseX, mouseY, partialTick);
        renderTooltip(g, mouseX, mouseY);

        if (mouseX >= leftPos + 8 && mouseX <= leftPos + 200 && mouseY >= topPos + 87 && mouseY <= topPos + 98) {
            if (font.width(statusText) > 192) {
                g.renderTooltip(font, font.split(Component.literal(statusText), 240), mouseX, mouseY);
            }
        } else if (!menu.hasPaper()
            && mouseX >= leftPos + 8 && mouseX <= leftPos + 26
            && mouseY >= topPos + 41 && mouseY <= topPos + 59) {
            g.renderTooltip(font, Component.translatable("gui.customdiscs.recorder.paper_slot"), mouseX, mouseY);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        g.drawString(font, title, 8, 6, 0x404040, false);
        int trackCount = menu.discTrackCount();
        if (trackCount > 1) {
            String badge = trackCount + "/" + CustomDiscsMod.MAX_DISC_PLAYLIST_SIZE;
            g.drawString(font, badge, imageWidth - 8 - font.width(badge), 6, 0x2060A0, false);
        }
        int color = statusText.startsWith("Ошибка") ? 0xAA0000 : 0x404040;
        String clipped = font.width(statusText) > 192
            ? font.plainSubstrByWidth(statusText, 184) + "..."
            : statusText;
        g.drawString(font, clipped, 8, 89, color, false);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (urlBox.isFocused() && keyCode != 256) {
            return urlBox.keyPressed(keyCode, scanCode, modifiers);
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}
