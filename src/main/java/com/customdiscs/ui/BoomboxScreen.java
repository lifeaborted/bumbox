package com.customdiscs.ui;

import com.customdiscs.audio.ClientBoomboxController;
import com.customdiscs.audio.EqualizerPresets;
import com.customdiscs.audio.EqualizerState;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.data.TokenStore;
import com.customdiscs.menu.BoomboxMenu;
import com.customdiscs.services.TrackProviders;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;

import java.util.List;
import java.util.Locale;

/**
 * GUI бумбокса: слот пластинки, транспорт, громкость и 10 вертикальных
 * ползунков эквалайзера. Ползунки рисуются кодом, без внешних текстур.
 */
public final class BoomboxScreen extends AbstractContainerScreen<BoomboxMenu> {
    private static final int COLOR_TEXT = ModUiTheme.TEXT;
    private static final int COLOR_MUTED = ModUiTheme.MUTED;
    private static final int COLOR_DIM = ModUiTheme.DIM;
    private static final int COLOR_ACCENT = ModUiTheme.ACCENT;
    private static final int COLOR_ACCENT_DIM = ModUiTheme.ACCENT_DIM;
    private static final int COLOR_WARN = ModUiTheme.WARN;
    private static final int COLOR_TRACK = ModUiTheme.TRACK_BG;
    private static final int COLOR_PANEL = ModUiTheme.WELL_BG;
    private static final int COLOR_SLOT = ModUiTheme.SLOT_BG;
    private static final int COLOR_BORDER = ModUiTheme.BEVEL_LIGHT;

    private static final int EQ_PANEL_TOP = 59;
    private static final int EQ_PANEL_BOTTOM = 150;
    private static final int BANDS_LEFT = 16;
    private static final int BANDS_RIGHT = 344;
    private static final int BAND_TOP = 86;
    private static final int BAND_BOTTOM = 122;
    private static final int BAND_MID = (BAND_TOP + BAND_BOTTOM) / 2;
    private static final int VOLUME_LEFT = 204;
    private static final int VOLUME_WIDTH = 144;
    private static final int VOLUME_Y = 49;

    private Button prevButton;
    private Button playButton;
    private Button nextButton;
    private Button stopButton;
    private Button repeatButton;
    private Button eqButton;
    private Button presetButton;
    private Button resetButton;
    private Button netModeButton;
    private Button netVkBtn;
    private Button netYaBtn;
    private Button netYtBtn;
    private Button netScBtn;
    private boolean networkTab;
    private int netScroll;
    private List<DiscTrackData> lastSlotPlaylist = List.of();
    private boolean slotInitialized;
    private static volatile List<TrackProviders.FavoriteTrack> boomboxFavorites = List.of();
    private static volatile String boomboxNetStatus = "Выберите сервис (требуется Антенна связи)";
    private static volatile boolean boomboxNetLoading = false;
    private int draggedBand = -1;
    private boolean draggingVolume;

    public BoomboxScreen(BoomboxMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = BoomboxMenu.GUI_WIDTH;
        this.imageHeight = BoomboxMenu.GUI_HEIGHT;
    }

    @Override
    protected void init() {
        super.init();
        int x = leftPos;
        int y = topPos;
        prevButton = addRenderableWidget(Button.builder(
                Component.translatable("gui.customdiscs.boombox.prev"), b -> ClientBoomboxController.playPrev()
            ).bounds(x + 204, y + 13, 20, 18).build());
        playButton = addRenderableWidget(Button.builder(
                Component.translatable("gui.customdiscs.boombox.play"), b -> onPlay()
            ).bounds(x + 226, y + 13, 56, 18).build());
        nextButton = addRenderableWidget(Button.builder(
                Component.translatable("gui.customdiscs.boombox.next"), b -> ClientBoomboxController.playNext()
            ).bounds(x + 284, y + 13, 20, 18).build());
        stopButton = addRenderableWidget(Button.builder(
                Component.translatable("gui.customdiscs.boombox.stop"), b -> ClientBoomboxController.stopActive()
            ).bounds(x + 306, y + 13, 42, 18).build());
        repeatButton = addRenderableWidget(Button.builder(
                Component.translatable("gui.customdiscs.boombox.repeat.off"),
                b -> ClientBoomboxController.toggleRepeat()
            ).bounds(x + 286, y + 32, 62, 13).build());
        eqButton = addRenderableWidget(Button.builder(
                Component.translatable("gui.customdiscs.boombox.eq.off"),
                b -> ClientBoomboxController.toggleEnabled()
            ).bounds(x + 12, y + 63, 76, 16).build());
        presetButton = addRenderableWidget(Button.builder(
                Component.translatable("gui.customdiscs.boombox.preset", ""),
                b -> ClientBoomboxController.cyclePreset()
            ).bounds(x + 92, y + 63, 126, 16).build());
        resetButton = addRenderableWidget(Button.builder(
                Component.translatable("gui.customdiscs.boombox.reset"),
                b -> ClientBoomboxController.applyPreset(EqualizerPresets.Preset.FLAT)
            ).bounds(x + 222, y + 63, 66, 16).build());
        netModeButton = addRenderableWidget(Button.builder(
                Component.literal("Сеть"),
                b -> {
                    if (menu.hasAntenna()) {
                        networkTab = !networkTab;
                        syncTabVisibility();
                    }
                }
            ).bounds(x + 292, y + 63, 56, 16).build());

        netVkBtn = addRenderableWidget(Button.builder(Component.literal("VK"), b -> loadNetFavorites("vk"))
            .bounds(x + 14, y + 63, 40, 16).build());
        netYaBtn = addRenderableWidget(Button.builder(Component.literal("Янд"), b -> loadNetFavorites("yandex"))
            .bounds(x + 58, y + 63, 44, 16).build());
        netYtBtn = addRenderableWidget(Button.builder(Component.literal("YT"), b -> loadNetFavorites("youtube"))
            .bounds(x + 106, y + 63, 36, 16).build());
        netScBtn = addRenderableWidget(Button.builder(Component.literal("SC"), b -> loadNetFavorites("soundcloud"))
            .bounds(x + 146, y + 63, 36, 16).build());
        syncTabVisibility();
        updateButtons();
    }

    private void syncTabVisibility() {
        boolean showNet = networkTab && menu.hasAntenna();
        if (eqButton != null) eqButton.visible = !showNet;
        if (presetButton != null) presetButton.visible = !showNet;
        if (resetButton != null) resetButton.visible = !showNet;
        if (netVkBtn != null) netVkBtn.visible = showNet;
        if (netYaBtn != null) netYaBtn.visible = showNet;
        if (netYtBtn != null) netYtBtn.visible = showNet;
        if (netScBtn != null) netScBtn.visible = showNet;
        if (netModeButton != null) {
            netModeButton.setMessage(Component.literal(showNet ? "EQ" : "Сеть"));
            netModeButton.active = menu.hasAntenna();
        }
    }

    private void loadNetFavorites(String service) {
        if (boomboxNetLoading || !menu.hasAntenna()) return;
        boomboxNetLoading = true;
        boomboxNetStatus = "Загрузка (" + service.toUpperCase(Locale.ROOT) + ")…";
        Thread.ofVirtual().start(() -> {
            try {
                List<TrackProviders.FavoriteTrack> loaded = TrackProviders.fetchFavorites(service, TokenStore.load(), 100);
                boomboxFavorites = List.copyOf(loaded);
                netScroll = 0;
                boomboxNetStatus = loaded.isEmpty() ? "Избранное пусто" : "Найдено: " + loaded.size() + " — кликните";
            } catch (Exception e) {
                boomboxNetStatus = "Ошибка: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            } finally {
                boomboxNetLoading = false;
            }
        });
    }

    private void onPlay() {
        List<DiscTrackData> playlist = menu.playlist();
        if (!playlist.isEmpty()) {
            RecordPlayerScreen.stopStationStream();
            ClientBoomboxController.togglePlayback(playlist, menu.boomboxId());
        } else if (ClientBoomboxController.currentTrack() != null) {
            ClientBoomboxController.togglePlayback(List.of(ClientBoomboxController.currentTrack()), menu.boomboxId());
        }
    }

    private void refreshState() {
        List<DiscTrackData> current = menu.playlist();
        if (!slotInitialized) {
            lastSlotPlaylist = current;
            slotInitialized = true;
        } else if (!sameTracks(lastSlotPlaylist, current)) {
            lastSlotPlaylist = current;
            if (!current.isEmpty()) {
                RecordPlayerScreen.stopStationStream();
            }
            ClientBoomboxController.onDiscChanged(current);
        }
        updateButtons();
    }

    private static boolean sameTracks(List<DiscTrackData> a, List<DiscTrackData> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).sha256().equals(b.get(i).sha256())) return false;
        }
        return true;
    }

    private void updateButtons() {
        if (playButton == null) return;
        List<DiscTrackData> playlist = menu.playlist();
        EqualizerState eq = ClientBoomboxController.equalizer();
        boolean hasDisc = !playlist.isEmpty();
        DiscTrackData activeOnline = (!hasDisc && menu.hasAntenna()) ? ClientBoomboxController.currentTrack() : null;
        boolean isCurrent = hasDisc ? ClientBoomboxController.isCurrentDisc(playlist) : (activeOnline != null);
        boolean pending = isCurrent && ClientBoomboxController.hasPending();
        boolean paused = hasDisc ? (isCurrent && ClientBoomboxController.isPausedDisc(playlist))
            : (activeOnline != null && ClientBoomboxController.isPaused(activeOnline));
        boolean playing = hasDisc ? (isCurrent && ClientBoomboxController.isPlayingDisc(playlist))
            : (activeOnline != null && ClientBoomboxController.isPlaying(activeOnline));
        boolean multi = playlist.size() > 1 && isCurrent;

        prevButton.active = multi;
        nextButton.active = multi;
        playButton.active = (hasDisc || activeOnline != null) && !pending;
        if (pending) {
            playButton.setMessage(Component.translatable("gui.customdiscs.boombox.loading"));
        } else if (playing) {
            playButton.setMessage(Component.translatable("gui.customdiscs.boombox.pause"));
        } else if (paused) {
            playButton.setMessage(Component.translatable("gui.customdiscs.boombox.resume"));
        } else {
            playButton.setMessage(Component.translatable("gui.customdiscs.boombox.play"));
        }
        stopButton.active = isCurrent;
        repeatButton.setMessage(Component.translatable(ClientBoomboxController.repeat()
            ? "gui.customdiscs.boombox.repeat.on" : "gui.customdiscs.boombox.repeat.off"));
        eqButton.setMessage(Component.translatable(eq.enabled()
            ? "gui.customdiscs.boombox.eq.on" : "gui.customdiscs.boombox.eq.off"));
        if (netModeButton != null) {
            netModeButton.active = menu.hasAntenna();
            if (!menu.hasAntenna() && networkTab) {
                networkTab = false;
                syncTabVisibility();
            }
        }
        String presetKey = eq.preset().equalsIgnoreCase(EqualizerState.CUSTOM_PRESET)
            ? "gui.customdiscs.boombox.preset.custom"
            : EqualizerPresets.byPresetName(eq.preset()).translationKey();
        presetButton.setMessage(Component.translatable("gui.customdiscs.boombox.preset",
            Component.translatable(presetKey)));
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        int x = leftPos;
        int y = topPos;
        int w = imageWidth;
        int h = imageHeight;

        ModUiTheme.drawPanel(graphics, x, y, w, h);
        ModUiTheme.drawHeaderAccent(graphics, x + 6, y + 4, 9, menu.hasAntenna() ? ModUiTheme.BRASS : COLOR_ACCENT);

        // Верхняя карточка текущего трека.
        ModUiTheme.drawWell(graphics, x + 8, y + 16, 191, 42);

        // Панель эквалайзера / сетевого избранного.
        ModUiTheme.drawWell(graphics, x + 8, y + EQ_PANEL_TOP, w - 16, EQ_PANEL_BOTTOM - EQ_PANEL_TOP);
        if (!networkTab) {
            for (int i = 1; i < EqualizerState.BAND_COUNT; i++) {
                int lineX = (int) Math.round(x + bandCenter(i) - (bandStep() / 2.0));
                graphics.fill(lineX, y + 84, lineX + 1, y + 146, 0xFF23262F);
            }
        } else {
            int lx = x + 14, ly = y + 83, lw = 332, rowH = 13;
            graphics.fill(lx, ly, lx + lw, ly + 5 * rowH, ModUiTheme.TRACK_BG);
            for (int r = 0; r < 5; r++) {
                int idx = netScroll + r;
                if (idx >= boomboxFavorites.size()) break;
                int ry = ly + r * rowH;
                graphics.fill(lx + 1, ry, lx + lw - 1, ry + rowH, r % 2 == 0 ? ModUiTheme.ROW_EVEN : ModUiTheme.ROW_ODD);
                if (mouseX >= lx && mouseX <= lx + lw && mouseY >= ry && mouseY < ry + rowH) {
                    graphics.renderOutline(lx + 1, ry, lw - 2, rowH, COLOR_ACCENT);
                }
            }
        }

        // Слоты: пластинка/альбом, инвентарь и хотбар.
        for (Slot slot : menu.slots) {
            ModUiTheme.drawSlot(graphics, x + slot.x, y + slot.y);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        refreshState();
        super.render(graphics, mouseX, mouseY, partialTick);
        renderEqualizer(graphics);
        if (!renderTooltips(graphics, mouseX, mouseY)) {
            renderTooltip(graphics, mouseX, mouseY);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        int textX = 36;
        List<DiscTrackData> playlist = menu.playlist();
        boolean isCurrent = !playlist.isEmpty() && ClientBoomboxController.isCurrentDisc(playlist);
        DiscTrackData onlineTrack = (playlist.isEmpty() && menu.hasAntenna()) ? ClientBoomboxController.currentTrack() : null;
        DiscTrackData data = playlist.isEmpty()
            ? onlineTrack
            : (isCurrent && ClientBoomboxController.currentTrack() != null
                ? ClientBoomboxController.currentTrack()
                : playlist.get(0));
        graphics.drawString(font, clip(title.getString(), 140), 14, 4, COLOR_TEXT, false);
        if (menu.hasAntenna()) {
            String badge = "✦ Антенна";
            graphics.drawString(font, badge, 198 - font.width(badge), 4, ModUiTheme.BRASS, false);
        }

        if (data == null) {
            graphics.drawString(font, clip(Component.translatable("gui.customdiscs.boombox.empty").getString(), 156),
                textX, 22, COLOR_TEXT, false);
            graphics.drawString(font, clip(Component.translatable("gui.customdiscs.boombox.empty.hint").getString(), 156),
                textX, 34, COLOR_MUTED, false);
        } else {
            graphics.drawString(font, clip(data.title(), 156), textX, 20, COLOR_TEXT, false);
            graphics.drawString(font,
                clip(data.artist().isBlank()
                    ? Component.translatable("gui.customdiscs.boombox.unknown_artist").getString()
                    : data.artist(), 156),
                textX, 31, COLOR_MUTED, false);
            String meta = trackMeta(data);
            if (playlist.size() > 1) {
                int idx = isCurrent ? (ClientBoomboxController.currentIndex() + 1) : 1;
                meta = meta + " • " + idx + "/" + playlist.size();
            }
            graphics.drawString(font, clip(meta, 156), textX, 41, COLOR_MUTED, false);
        }

        int statusColor = COLOR_MUTED;
        String status = Component.translatable("gui.customdiscs.boombox.status.ready").getString();
        if (data == null) {
            status = Component.translatable("gui.customdiscs.boombox.status.empty").getString();
        } else if (isCurrent && ClientBoomboxController.hasPending()) {
            status = Component.translatable("gui.customdiscs.boombox.status.loading").getString();
            statusColor = COLOR_WARN;
        } else if (isCurrent && ClientBoomboxController.isPausedDisc(playlist)) {
            status = Component.translatable("gui.customdiscs.boombox.status.paused").getString();
            statusColor = COLOR_WARN;
        } else if (isCurrent && ClientBoomboxController.isPlayingDisc(playlist)) {
            status = Component.translatable("gui.customdiscs.boombox.status.playing").getString();
            statusColor = COLOR_ACCENT;
        }
        graphics.drawString(font, clip(status, 156), textX, 50, statusColor, false);

        graphics.drawString(font, Component.translatable(
                "gui.customdiscs.boombox.volume", Math.round(ClientBoomboxController.volume() * 100.0f)
            ).getString(), 204, 37, COLOR_MUTED, false);
        if (networkTab) {
            graphics.drawString(font, clip(boomboxNetStatus, 102), 186, 67, COLOR_MUTED, false);
            int lx = 14, ly = 83, lw = 332, rowH = 13;
            if (boomboxFavorites.isEmpty()) {
                graphics.drawString(font, clip("Нажмите VK / Янд / YT / SC для загрузки избранного", lw - 8),
                    lx + 4, ly + 26, COLOR_MUTED, false);
            } else {
                for (int r = 0; r < 5; r++) {
                    int idx = netScroll + r;
                    if (idx >= boomboxFavorites.size()) break;
                    TrackProviders.FavoriteTrack t = boomboxFavorites.get(idx);
                    int ry = ly + r * rowH + 3;
                    String line = (idx + 1) + ". " + t.artist() + " — " + t.title();
                    graphics.drawString(font, clip(line, lw - 38), lx + 4, ry, COLOR_TEXT, false);
                }
            }
            return;
        }
        graphics.drawString(font, "EQ", 12, 151, COLOR_DIM, false);
        graphics.drawString(font, clip(Component.translatable("gui.customdiscs.boombox.eq.hint").getString(), 328),
            28, 151, COLOR_DIM, false);

        // Пространство над сеткой инвентаря подсказывает, что происходит.
        if (draggedBand >= 0 || isHoveringBand(mouseX - leftPos, mouseY - topPos) >= 0) {
            int band = draggedBand >= 0 ? draggedBand : isHoveringBand(mouseX - leftPos, mouseY - topPos);
            EqualizerState eq = ClientBoomboxController.equalizer();
            graphics.drawString(font, String.format(Locale.ROOT, "%s: %+.0f %s",
                    bandLabel(band), eq.gainDb(band),
                    Component.translatable("gui.customdiscs.boombox.db").getString()),
                230, 151, COLOR_ACCENT, false);
        }
    }

    private void renderEqualizer(GuiGraphics graphics) {
        EqualizerState eq = ClientBoomboxController.equalizer();
        boolean enabled = eq.enabled();

        int volX = leftPos + VOLUME_LEFT;
        int volY = topPos + VOLUME_Y;
        graphics.fill(volX, volY, volX + VOLUME_WIDTH, volY + 5, COLOR_TRACK);
        int fill = Math.round((VOLUME_WIDTH - 2) * ClientBoomboxController.volume());
        graphics.fill(volX + 1, volY + 1, volX + 1 + fill, volY + 4, COLOR_ACCENT_DIM);
        int knobX = Math.max(volX, Math.min(volX + VOLUME_WIDTH - 3, volX + fill));
        graphics.fill(knobX, volY - 2, knobX + 3, volY + 7, COLOR_ACCENT);
        if (networkTab) return;

        for (int band = 0; band < EqualizerState.BAND_COUNT; band++) {
            int cx = leftPos + (int) Math.round(bandCenter(band));
            int top = topPos + BAND_TOP;
            int bottom = topPos + BAND_BOTTOM;
            int mid = topPos + BAND_MID;
            float gain = eq.gainDb(band);
            int valueY = Math.round(mid - gain * ((BAND_MID - BAND_TOP) / 12.0f));

            graphics.fill(cx - 2, top, cx + 2, bottom + 1, COLOR_TRACK);
            graphics.fill(cx - 7, mid, cx + 8, mid + 1, COLOR_DIM);
            if (enabled) {
                if (valueY <= mid) {
                    graphics.fill(cx - 2, valueY, cx + 2, mid, COLOR_ACCENT);
                } else {
                    graphics.fill(cx - 2, mid + 1, cx + 2, valueY + 1, COLOR_ACCENT);
                }
                graphics.fill(cx - 7, valueY - 1, cx + 8, valueY + 2, 0xFFB7FFF5);
            } else {
                graphics.fill(cx - 1, Math.min(mid, valueY), cx + 2, Math.max(mid, valueY) + 1, COLOR_DIM);
                graphics.fill(cx - 5, valueY - 1, cx + 6, valueY + 2, COLOR_MUTED);
            }

            String label = EqualizerPresets.FREQUENCY_LABELS[band];
            graphics.drawCenteredString(font, label, cx, topPos + 127, COLOR_MUTED);
            String value = String.format(Locale.ROOT, "%+.0f", gain);
            int valueColor = enabled
                ? (gain > 0 ? COLOR_ACCENT : gain < 0 ? COLOR_WARN : COLOR_TEXT)
                : COLOR_DIM;
            graphics.drawCenteredString(font, value, cx, topPos + 138, valueColor);
        }
    }

    private boolean renderTooltips(GuiGraphics graphics, int mouseX, int mouseY) {
        int band = draggedBand >= 0 ? draggedBand : isHoveringBand(mouseX - leftPos, mouseY - topPos);
        if (band >= 0) {
            EqualizerState eq = ClientBoomboxController.equalizer();
            String line = String.format(Locale.ROOT, "%s — %+.0f дБ",
                bandLabelFull(band), eq.gainDb(band));
            graphics.renderTooltip(font, font.split(Component.literal(line), 170), mouseX, mouseY);
            return true;
        }
        if (isHoveringVolume(mouseX - leftPos, mouseY - topPos)) {
            String line = Component.translatable("gui.customdiscs.boombox.volume.tip").getString();
            graphics.renderTooltip(font, font.split(Component.literal(line), 170), mouseX, mouseY);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            if (networkTab && menu.hasAntenna()) {
                double rx = mouseX - leftPos;
                double ry = mouseY - topPos;
                if (rx >= 14 && rx <= 346 && ry >= 83 && ry < 83 + 5 * 13) {
                    int idx = netScroll + (int) ((ry - 83) / 13);
                    if (idx >= 0 && idx < boomboxFavorites.size()) {
                        streamFavoriteOnBoombox(idx);
                        return true;
                    }
                }
            } else {
                int band = isHoveringBand(mouseX - leftPos, mouseY - topPos);
                if (band >= 0) {
                    draggedBand = band;
                    applyBandFromMouse(band, mouseY);
                    return true;
                }
            }
            if (isHoveringVolume(mouseX - leftPos, mouseY - topPos)) {
                draggingVolume = true;
                applyVolumeFromMouse(mouseX);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private void streamFavoriteOnBoombox(int index) {
        if (index < 0 || index >= boomboxFavorites.size()) return;
        TrackProviders.FavoriteTrack track = boomboxFavorites.get(index);
        boomboxNetStatus = "Загрузка: " + track.title();
        Thread.ofVirtual().start(() -> {
            try {
                var resolved = TrackProviders.resolve(track.url(), TokenStore.load());
                com.customdiscs.audio.PureJavaAudioDecoder.PreparedAudio prepared;
                try (var in = resolved.audioStream()) {
                    prepared = com.customdiscs.audio.PureJavaAudioDecoder.prepareRawForStorage(in, DiscTrackData.MAX_DURATION_SEC);
                }
                byte[] payload = com.customdiscs.audio.CoverArt.attach(prepared.vkraBytes(), resolved.artwork());
                String sha = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(payload));
                com.customdiscs.data.DiscCacheManager.clientCache().put(sha, payload);
                DiscTrackData data = new DiscTrackData(sha, track.url(), resolved.source(),
                    resolved.artist(), resolved.title(), prepared.durationSec(), resolved.labelColor());
                net.minecraft.client.Minecraft.getInstance().execute(() -> {
                    RecordPlayerScreen.stopStationStream();
                    ClientBoomboxController.togglePlayback(List.of(data), menu.boomboxId());
                    boomboxNetStatus = "Играет: " + data.title();
                });
            } catch (Exception e) {
                boomboxNetStatus = "Ошибка: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            }
        });
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (draggedBand >= 0 && button == 0) {
            applyBandFromMouse(draggedBand, mouseY);
            return true;
        }
        if (draggingVolume && button == 0) {
            applyVolumeFromMouse(mouseX);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == 0 && (draggedBand >= 0 || draggingVolume)) {
            draggedBand = -1;
            draggingVolume = false;
            ClientBoomboxController.saveNow();
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (networkTab && boomboxFavorites.size() > 5 && scrollY != 0.0) {
            int max = Math.max(0, boomboxFavorites.size() - 5);
            netScroll = Math.max(0, Math.min(max, netScroll + (scrollY > 0 ? -1 : 1)));
            return true;
        }
        int band = isHoveringBand(mouseX - leftPos, mouseY - topPos);
        if (band >= 0 && scrollY != 0.0) {
            EqualizerState eq = ClientBoomboxController.equalizer();
            ClientBoomboxController.setBandGain(band,
                eq.gainDb(band) + (scrollY > 0 ? 1 : -1));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public void removed() {
        ClientBoomboxController.saveNow();
        super.removed();
    }

    private void applyBandFromMouse(int band, double mouseY) {
        double relativeY = mouseY - topPos;
        float db = (float) ((BAND_MID - relativeY) / ((BAND_MID - BAND_TOP) / 12.0));
        db = Math.max(-12.0f, Math.min(12.0f, Math.round(db)));
        ClientBoomboxController.setBandGain(band, db);
    }

    private void applyVolumeFromMouse(double mouseX) {
        float value = (float) ((mouseX - (leftPos + VOLUME_LEFT)) / VOLUME_WIDTH);
        ClientBoomboxController.setVolume(value);
    }

    private int isHoveringBand(double relativeX, double relativeY) {
        if (relativeX < BANDS_LEFT || relativeX >= BANDS_RIGHT) return -1;
        if (relativeY < 82 || relativeY > 148) return -1;
        double step = bandStep();
        int band = (int) Math.floor((relativeX - BANDS_LEFT) / step);
        return band >= 0 && band < EqualizerState.BAND_COUNT ? band : -1;
    }

    private boolean isHoveringVolume(double relativeX, double relativeY) {
        return relativeX >= VOLUME_LEFT - 4 && relativeX <= VOLUME_LEFT + VOLUME_WIDTH + 4
            && relativeY >= VOLUME_Y - 5 && relativeY <= VOLUME_Y + 11;
    }

    private static double bandStep() {
        return (BANDS_RIGHT - BANDS_LEFT) / (double) EqualizerState.BAND_COUNT;
    }

    private static double bandCenter(int band) {
        return BANDS_LEFT + (band + 0.5) * bandStep();
    }

    private static String bandLabel(int band) {
        return EqualizerPresets.FREQUENCY_LABELS[band];
    }

    private static String bandLabelFull(int band) {
        float hz = EqualizerPresets.FREQUENCIES_HZ[band];
        return hz >= 1000.0f ? String.format(Locale.ROOT, "%.0f кГц", hz / 1000.0f)
            : String.format(Locale.ROOT, "%.0f Гц", hz);
    }

    private static String trackMeta(DiscTrackData data) {
        int seconds = Math.max(0, data.durationSec());
        return String.format(Locale.ROOT, "%s • %d:%02d",
            data.source().toUpperCase(Locale.ROOT), seconds / 60, seconds % 60);
    }

    private String clip(String text, int maxWidth) {
        if (text == null) return "";
        if (font.width(text) <= maxWidth) return text;
        return font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("…"))) + "…";
    }
}
