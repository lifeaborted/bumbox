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
import net.minecraft.world.inventory.Slot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

public class DiscRecorderScreen extends AbstractContainerScreen<DiscRecorderMenu> {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private static final int MAX_PLAYLIST_IMPORT = 20;

    private EditBox urlBox;
    private Button accHeaderBtn;
    private Button overwriteButton;
    private Button appendButton;
    private Button printCoverButton;
    private Button clearButton;
    private volatile String statusText = "Вставьте диск и URL";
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

        accHeaderBtn = addRenderableWidget(Button.builder(
            Component.literal("Акк."), b -> minecraft.setScreen(new AuthScreen(this)))
            .bounds(x + imageWidth - 34, y + 2, 28, 13).build());

        urlBox = new EditBox(font, x + 34, y + 20, 166, 16, Component.literal("URL"));
        boolean bukkit = BukkitDeviceUi.active(menu);
        urlBox.setMaxLength(bukkit ? 1024 : 512);
        urlBox.setHint(Component.literal(bukkit ? "URL трека/плейлиста или путь к файлу" : "Ссылка на трек или плейлист"));
        if (bukkit) statusText = "Вставьте пластинку и URL (или путь к файлу)";
        addRenderableWidget(urlBox);

        overwriteButton = Button.builder(
                Component.translatable("gui.customdiscs.recorder.overwrite"),
                btn -> startRecording(false))
            .bounds(x + 34, y + 40, 80, 17).build();
        addRenderableWidget(overwriteButton);

        appendButton = Button.builder(
                Component.translatable("gui.customdiscs.recorder.append"),
                btn -> startRecording(true))
            .bounds(x + 118, y + 40, 82, 17).build();
        addRenderableWidget(appendButton);

        // Кнопки «Печать обложки» и «Очистить» с отступом 4px — без обрезки и наложения
        printCoverButton = Button.builder(
                Component.translatable("gui.customdiscs.recorder.print_cover"),
                btn -> printCover())
            .bounds(x + 34, y + 61, 100, 17).build();
        addRenderableWidget(printCoverButton);

        clearButton = Button.builder(
                Component.translatable("gui.customdiscs.recorder.clear"),
                btn -> clearDisc())
            .bounds(x + 138, y + 61, 62, 17).build();
        addRenderableWidget(clearButton);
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
        if (BukkitDeviceUi.send(menu, BukkitDeviceUi.COVER)) return;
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
        if (BukkitDeviceUi.send(menu, BukkitDeviceUi.CLEAR)) return;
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

        if (BukkitDeviceUi.active(menu)) {
            if (!BukkitDeviceUi.state(menu).contains("customdiscs:panel_most")) return;
            if (com.customdiscs.audio.BukkitRecordingClient.isUrl(url)) {
                int importLimit = Math.min(MAX_PLAYLIST_IMPORT, room);
                com.customdiscs.audio.BukkitRecordingClient.prepareUrl(
                    url, appendMode, importLimit,
                    text -> statusText = text,
                    () -> BukkitDeviceUi.send(menu, BukkitDeviceUi.RECORD),
                    () -> BukkitDeviceUi.send(menu, BukkitDeviceUi.APPEND)
                );
            } else if (com.customdiscs.audio.BukkitRecordingClient.prepare(url, text -> statusText = text) != 0) {
                BukkitDeviceUi.send(menu, appendMode ? BukkitDeviceUi.APPEND : BukkitDeviceUi.RECORD);
                statusText = "Подготовка аудиофайла…";
            }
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
                        int labelColor = CoverArt.labelColor(payload);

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
                            resolved.artist(), resolved.title(), prepared.durationSec(), labelColor);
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
            } catch (Exception | LinkageError ex) {
                LOGGER.error("Failed to record disc from URL: {}", url, ex);
                String msg = ex.getMessage() != null && !ex.getMessage().isBlank()
                    ? (ex instanceof LinkageError ? ex.getClass().getSimpleName() + ": " + ex.getMessage() : ex.getMessage())
                    : ex.getClass().getSimpleName();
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
        ModUiTheme.drawPanel(g, leftPos, topPos, imageWidth, imageHeight);
        ModUiTheme.drawHeaderAccent(g, leftPos + 6, topPos + 4, 9, ModUiTheme.ACCENT);
        ModUiTheme.drawWell(g, leftPos + 6, topPos + 16, imageWidth - 12, 86);
        ModUiTheme.drawBar(g, leftPos + 10, topPos + 82, imageWidth - 20, 5, progress);

        // Все слоты (диск, бумага, инвентарь, хотбар) в едином утопленном стиле с чёткими границами
        for (Slot slot : menu.slots) {
            ModUiTheme.drawSlot(g, leftPos + slot.x, topPos + slot.y);
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        BukkitDeviceUi.sync(menu);
        if (BukkitDeviceUi.active(menu)) {
            busy = com.customdiscs.audio.BukkitRecordingClient.busy();
            progress = com.customdiscs.audio.BukkitRecordingClient.progress();
            if (!busy && statusText.equals("Отправка записи на сервер…")) statusText = "Готово: пластинка в слоте";
        }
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

        if (mouseX >= leftPos + 10 && mouseX <= leftPos + imageWidth - 10 && mouseY >= topPos + 88 && mouseY <= topPos + 100) {
            if (font.width(statusText) > imageWidth - 20) {
                g.renderTooltip(font, font.split(Component.literal(statusText), 240), mouseX, mouseY);
            }
        } else if (!menu.hasPaper()
            && mouseX >= leftPos + 9 && mouseX <= leftPos + 27
            && mouseY >= topPos + 41 && mouseY <= topPos + 59) {
            g.renderTooltip(font, Component.translatable("gui.customdiscs.recorder.paper_slot"), mouseX, mouseY);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        g.drawString(font, title, 12, 4, ModUiTheme.PEACH, false);
        int trackCount = menu.discTrackCount();
        if (trackCount > 1) {
            String badge = trackCount + "/" + CustomDiscsMod.MAX_DISC_PLAYLIST_SIZE;
            g.drawString(font, badge, imageWidth - 38 - font.width(badge), 4, ModUiTheme.BRASS, false);
        }
        int color = statusText.startsWith("Ошибка") ? ModUiTheme.LIVE
            : statusText.startsWith("Готово") ? ModUiTheme.ACCENT : ModUiTheme.MUTED;
        int maxW = imageWidth - 20;
        String clipped = font.width(statusText) > maxW
            ? font.plainSubstrByWidth(statusText, Math.max(0, maxW - font.width("…"))) + "…"
            : statusText;
        g.drawString(font, clipped, 10, 90, color, false);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (urlBox.isFocused() && keyCode != 256) {
            return urlBox.keyPressed(keyCode, scanCode, modifiers);
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}
