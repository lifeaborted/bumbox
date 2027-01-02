package com.customdiscs.ui;

import com.customdiscs.audio.ClientBoomboxController;
import com.customdiscs.audio.OnlineStreamEngine;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.data.FavoritesCache;
import com.customdiscs.data.TokenStore;
import com.customdiscs.menu.BoomboxMenu;
import com.customdiscs.services.TrackProviders;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * GUI переносного бумбокса в едином стиле Vanilla / Deepslate:
 * - основное окно 240×250 со стандартной сеткой инвентаря 18×18 по центру (162px);
 * - список треков и вкладки платформ (VK / Янд / YT / SC) всегда доступны;
 * - 10-полосный эквалайзер вынесен в выдвижную боковую панель справа.
 */
public final class BoomboxScreen extends AbstractContainerScreen<BoomboxMenu> {
    private static final int INFO_WELL_X = 8;
    private static final int INFO_WELL_Y = 16;
    private static final int INFO_WELL_W = 214;
    private static final int INFO_WELL_H = 44;

    private static final int VOLUME_LEFT = 140;
    private static final int VOLUME_WIDTH = 76;
    private static final int VOLUME_Y = 49;

    private static final int LIST_X = 8;
    private static final int LIST_Y = 79;
    private static final int LIST_W = 214;
    private static final int ROW_H = 11;
    private static final int VISIBLE_ROWS = 5;
    private static final int LIST_H = VISIBLE_ROWS * ROW_H + 1;
    private static final int SERVICES_Y = 63;
    private static final int CONTROLS_Y = LIST_Y + LIST_H + 3;
    private static final int SCROLL_W = 6;
    private static final int SCROLL_X = LIST_X + LIST_W - SCROLL_W - 1;

    private final EqualizerSidePanel eqPanel = new EqualizerSidePanel();
    private boolean inlineEqualizer;

    private Button eqToggleBtn;
    private Button accHeaderBtn;
    private Button prevButton;
    private PlaybackButton playButton;
    private Button nextButton;
    private Button stopButton;
    private PlaybackButton shuffleButton;
    private PlaybackButton repeatButton;
    private Button netVkBtn;
    private Button netYaBtn;
    private Button netYtBtn;
    private Button netScBtn;

    private static final Random RANDOM = new Random();
    private int listScroll;
    private List<DiscTrackData> lastSlotPlaylist = List.of();
    private boolean slotInitialized;
    private static volatile List<TrackProviders.FavoriteTrack> boomboxFavorites = List.of();
    private static volatile String boomboxService = "";
    private static volatile int boomboxFavIndex = -1;
    private static volatile String boomboxNetStatus = "Выберите сервис";
    private static volatile boolean boomboxNetLoading = false;
    private boolean draggingVolume;
    private boolean draggingScroll;

    public BoomboxScreen(BoomboxMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = BoomboxMenu.GUI_WIDTH;
        this.imageHeight = BoomboxMenu.GUI_HEIGHT;
    }

    @Override
    protected void init() {
        super.init();
        int combinedWidth = imageWidth + EqualizerSidePanel.GAP + EqualizerSidePanel.WIDTH;
        inlineEqualizer = width < combinedWidth + 8;
        int x = leftPos;
        int y = topPos;

        accHeaderBtn = addRenderableWidget(Button.builder(
            Component.literal("Акк."), b -> minecraft.setScreen(new AuthScreen(this)))
            .bounds(x + imageWidth - 60, y + 2, 28, 13).build());

        eqToggleBtn = addRenderableWidget(Button.builder(
            Component.literal("EQ"), b -> {
                eqPanel.toggleVisibility();
                leftPos = eqPanel.centerLayout(width, imageWidth, leftPos, children());
                updatePlaybackWidgets();
            }).bounds(x + imageWidth - 30, y + 2, 24, 13).build());

        prevButton = addRenderableWidget(new PlaybackButton(x + 8, y + CONTROLS_Y, 20, PlaybackButton.Icon.PREVIOUS,
            "gui.customdiscs.playback.previous", b -> onPrev()));
        playButton = addRenderableWidget(new PlaybackButton(x + 30, y + CONTROLS_Y, 46, PlaybackButton.Icon.PLAY,
            "gui.customdiscs.boombox.play", b -> onPlay()));
        nextButton = addRenderableWidget(new PlaybackButton(x + 78, y + CONTROLS_Y, 20, PlaybackButton.Icon.NEXT,
            "gui.customdiscs.playback.next", b -> onNext()));
        stopButton = addRenderableWidget(new PlaybackButton(x + 100, y + CONTROLS_Y, 20, PlaybackButton.Icon.STOP,
            "gui.customdiscs.boombox.stop", b -> {
                if (isOnlinePlayingOnBoombox()) {
                    ClientBoomboxController.stopActive();
                } else if (!BukkitDeviceUi.send(menu, BukkitDeviceUi.STOP)) {
                    ClientBoomboxController.stopActive();
                }
            }
        ));
        shuffleButton = addRenderableWidget(new PlaybackButton(x + 122, y + CONTROLS_Y, 49, PlaybackButton.Icon.SHUFFLE,
            "gui.customdiscs.playback.shuffle", b -> {
                if (isOnlinePlayingOnBoombox() || !BukkitDeviceUi.send(menu, BukkitDeviceUi.SHUFFLE)) {
                    ClientBoomboxController.toggleShuffle();
                }
            }
        ));
        repeatButton = addRenderableWidget(new PlaybackButton(x + 173, y + CONTROLS_Y, 49, PlaybackButton.Icon.REPEAT,
            "gui.customdiscs.playback.repeat", b -> {
                if (isOnlinePlayingOnBoombox() || !BukkitDeviceUi.send(menu, BukkitDeviceUi.REPEAT)) {
                    ClientBoomboxController.toggleRepeat();
                }
            }
        ));

        int serviceGap = 2;
        int serviceWidth = (LIST_W - 3 * serviceGap) / 4;
        int serviceStep = serviceWidth + serviceGap;
        netVkBtn = addRenderableWidget(Button.builder(Component.literal("VK"), b -> loadNetFavorites("vk"))
            .bounds(x + LIST_X, y + SERVICES_Y, serviceWidth, 14).build());
        netYaBtn = addRenderableWidget(Button.builder(Component.literal("Янд"), b -> loadNetFavorites("yandex"))
            .bounds(x + LIST_X + serviceStep, y + SERVICES_Y, serviceWidth, 14).build());
        netYtBtn = addRenderableWidget(Button.builder(Component.literal("YT"), b -> loadNetFavorites("youtube"))
            .bounds(x + LIST_X + 2 * serviceStep, y + SERVICES_Y, serviceWidth, 14).build());
        netScBtn = addRenderableWidget(Button.builder(Component.literal("SC"), b -> loadNetFavorites("soundcloud"))
            .bounds(x + LIST_X + 3 * serviceStep, y + SERVICES_Y, serviceWidth, 14).build());

        int eqX = inlineEqualizer ? x + (imageWidth - EqualizerSidePanel.WIDTH) / 2
            : x + imageWidth + EqualizerSidePanel.GAP;
        eqPanel.init(eqX, inlineEqualizer ? y + 16 : y, inlineEqualizer, this::addRenderableWidget);
        leftPos = eqPanel.centerLayout(width, imageWidth, leftPos, children());
        updatePlaybackWidgets();
        updateButtons();
    }

    private boolean showingInlineEqualizer() {
        return inlineEqualizer && eqPanel.isVisible();
    }

    private void updatePlaybackWidgets() {
        boolean visible = !showingInlineEqualizer();
        prevButton.visible = playButton.visible = nextButton.visible = stopButton.visible = visible;
        shuffleButton.visible = repeatButton.visible = visible;
        netVkBtn.visible = netYaBtn.visible = netYtBtn.visible = netScBtn.visible = visible;
    }

    private void loadNetFavorites(String service) {
        if (!menu.hasAntenna()) return;
        String prevService = boomboxService;
        FavoritesCache.Entry cached = FavoritesCache.get(service);
        if (!cached.isEmpty()) {
            boomboxFavorites = cached.tracks();
            boomboxService = service;
            boomboxFavIndex = -1;
            listScroll = 0;
            boomboxNetStatus = "Треков: " + cached.tracks().size();
        }
        boolean forceRefresh = service.equalsIgnoreCase(prevService);
        if (!cached.isEmpty() && !cached.isStale(FavoritesCache.DEFAULT_TTL_MS) && !forceRefresh) {
            return;
        }
        if (boomboxNetLoading) return;
        boomboxService = service;
        boomboxNetLoading = true;
        boomboxNetStatus = cached.isEmpty()
            ? "Загрузка (" + service.toUpperCase(Locale.ROOT) + ")…"
            : "Обновление: " + cached.tracks().size() + "…";
        Thread.ofVirtual().start(() -> {
            try {
                List<TrackProviders.FavoriteTrack> loaded = TrackProviders.fetchFavorites(
                    service, TokenStore.load(), TrackProviders.DEFAULT_FAVORITES_LIMIT,
                    partial -> {
                        if (service.equalsIgnoreCase(boomboxService)) {
                            boomboxFavorites = partial;
                            boomboxNetStatus = "Загрузка: " + partial.size() + "…";
                        }
                    }
                );
                FavoritesCache.put(service, loaded);
                if (service.equalsIgnoreCase(boomboxService)) {
                    boomboxFavorites = List.copyOf(loaded);
                    if (cached.isEmpty()) {
                        boomboxFavIndex = -1;
                        listScroll = 0;
                    }
                    boomboxNetStatus = loaded.isEmpty() ? "Избранное пусто" : "Треков: " + loaded.size();
                }
            } catch (Exception e) {
                boomboxNetStatus = "Ошибка: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            } finally {
                boomboxNetLoading = false;
            }
        });
    }

    private boolean isOnlinePlayingOnBoombox() {
        DiscTrackData cur = ClientBoomboxController.currentTrack();
        return cur != null && cur.sha256().startsWith("stream:");
    }

    private boolean showingFavorites() {
        return menu.hasAntenna() && !boomboxFavorites.isEmpty();
    }

    private int currentListSize() {
        return showingFavorites() ? boomboxFavorites.size() : menu.playlist().size();
    }

    private void onPrev() {
        if (isOnlinePlayingOnBoombox() && menu.hasAntenna() && !boomboxFavorites.isEmpty()) {
            playAdjacentOnline(-1);
            return;
        }
        if (BukkitDeviceUi.send(menu, BukkitDeviceUi.PREV)) return;
        ClientBoomboxController.playPrev();
    }

    private void onNext() {
        if (isOnlinePlayingOnBoombox() && menu.hasAntenna() && !boomboxFavorites.isEmpty()) {
            playAdjacentOnline(1);
            return;
        }
        if (BukkitDeviceUi.send(menu, BukkitDeviceUi.NEXT)) return;
        ClientBoomboxController.playNext();
    }

    private void playAdjacentOnline(int delta) {
        List<TrackProviders.FavoriteTrack> list = boomboxFavorites;
        if (list.isEmpty()) return;
        int next;
        if (ClientBoomboxController.shuffle() && list.size() > 1) {
            next = RANDOM.nextInt(list.size());
            if (next == boomboxFavIndex) next = (next + 1) % list.size();
        } else {
            int cur = boomboxFavIndex < 0 ? 0 : boomboxFavIndex;
            next = (cur + delta + list.size()) % list.size();
        }
        streamFavoriteOnBoombox(next);
    }

    private void onPlay() {
        if (isOnlinePlayingOnBoombox() && ClientBoomboxController.currentTrack() != null) {
            ClientBoomboxController.togglePlayback(List.of(ClientBoomboxController.currentTrack()), menu.boomboxId());
            return;
        }
        if (BukkitDeviceUi.send(menu, BukkitDeviceUi.PLAY)) return;
        List<DiscTrackData> playlist = menu.playlist();
        if (!playlist.isEmpty()) {
            RecordPlayerScreen.stopStationStream();
            ClientBoomboxController.togglePlayback(playlist, menu.boomboxId());
        } else if (ClientBoomboxController.currentTrack() != null) {
            ClientBoomboxController.togglePlayback(List.of(ClientBoomboxController.currentTrack()), menu.boomboxId());
        }
    }

    private void refreshState() {
        BukkitDeviceUi.sync(menu);
        if (BukkitDeviceUi.active(menu)) {
            updateButtons();
            return;
        }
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
        if (!menu.hasAntenna() && isOnlinePlayingOnBoombox()) {
            OnlineStreamEngine.cancelAll();
            ClientBoomboxController.stopActive();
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
        boolean antenna = menu.hasAntenna();
        boolean hasDisc = !playlist.isEmpty();
        DiscTrackData activeOnline = (!hasDisc && antenna) ? ClientBoomboxController.currentTrack() : null;
        boolean isCurrent = hasDisc ? ClientBoomboxController.isCurrentDisc(playlist) : (activeOnline != null);
        boolean pending = isCurrent && ClientBoomboxController.hasPending();
        boolean paused = hasDisc ? (isCurrent && ClientBoomboxController.isPausedDisc(playlist))
            : (activeOnline != null && ClientBoomboxController.isPaused(activeOnline));
        boolean playing = hasDisc ? (isCurrent && ClientBoomboxController.isPlayingDisc(playlist))
            : (activeOnline != null && ClientBoomboxController.isPlaying(activeOnline));
        boolean multi = (playlist.size() > 1 && isCurrent)
            || (isOnlinePlayingOnBoombox() && antenna && boomboxFavorites.size() > 1);

        boolean bukkit = BukkitDeviceUi.active(menu);
        boolean onlineOnBoombox = isOnlinePlayingOnBoombox();
        var state = BukkitDeviceUi.state(menu);
        if (bukkit && !onlineOnBoombox) {
            playing = state.getBoolean("customdiscs:playing");
            paused = state.getBoolean("customdiscs:paused");
            isCurrent = playing || paused;
            pending = false;
            multi = playlist.size() > 1;
            activeOnline = null;
        }
        prevButton.active = multi;
        nextButton.active = multi;
        playButton.active = (hasDisc || activeOnline != null || onlineOnBoombox || state.getBoolean("customdiscs:broadcast")) && !pending;
        if (pending) {
            playButton.show(PlaybackButton.Icon.LOADING, "gui.customdiscs.boombox.loading");
        } else if (playing) {
            playButton.show(PlaybackButton.Icon.PAUSE, "gui.customdiscs.boombox.pause");
        } else if (paused) {
            playButton.show(PlaybackButton.Icon.PLAY, "gui.customdiscs.boombox.resume");
        } else {
            playButton.show(PlaybackButton.Icon.PLAY, "gui.customdiscs.boombox.play");
        }
        stopButton.active = isCurrent;
        boolean shufNow = (bukkit && !onlineOnBoombox) ? state.getBoolean("customdiscs:shuffle") : ClientBoomboxController.shuffle();
        boolean repNow = (bukkit && !onlineOnBoombox) ? state.getBoolean("customdiscs:repeat") : ClientBoomboxController.repeat();
        shuffleButton.setSelected(shufNow);
        repeatButton.setSelected(repNow);

        if (netVkBtn != null) netVkBtn.active = antenna && !boomboxNetLoading;
        if (netYaBtn != null) netYaBtn.active = antenna && !boomboxNetLoading;
        if (netYtBtn != null) netYtBtn.active = antenna && !boomboxNetLoading;
        if (netScBtn != null) netScBtn.active = antenna && !boomboxNetLoading;
        if (eqToggleBtn != null) {
            eqToggleBtn.setMessage(Component.literal(eqPanel.isVisible() ? "EQ<" : "EQ>"));
        }
        eqPanel.syncWidgets();
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        int x = leftPos;
        int y = topPos;

        ModUiTheme.drawPanel(graphics, x, y, imageWidth, imageHeight);
        ModUiTheme.drawHeaderAccent(graphics, x + 6, y + 4, 9, menu.hasAntenna() ? ModUiTheme.ACCENT : ModUiTheme.BRASS);
        if (!showingInlineEqualizer()) drawPlaybackBackground(graphics, x, y, mouseX, mouseY);

        for (Slot slot : menu.slots) {
            ModUiTheme.drawSlot(graphics, x + slot.x, y + slot.y);
        }
        int antX = x + BoomboxMenu.ANTENNA_X - 1;
        int antY = y + BoomboxMenu.ANTENNA_Y - 1;
        graphics.renderOutline(antX, antY, 18, 18, menu.hasAntenna() ? ModUiTheme.ACCENT : ModUiTheme.BRASS);
        eqPanel.render(graphics, font, mouseX, mouseY);
    }

    private void drawPlaybackBackground(GuiGraphics graphics, int x, int y, int mouseX, int mouseY) {
        // Верхняя карточка текущего трека (слоты диска и антенны слева + статус и громкость).
        ModUiTheme.drawWell(graphics, x + INFO_WELL_X, y + INFO_WELL_Y, INFO_WELL_W, INFO_WELL_H);

        // Список треков
        int lx = x + LIST_X;
        int ly = y + LIST_Y;
        int rowRight = x + SCROLL_X - 2;
        ModUiTheme.drawWell(graphics, lx, ly, LIST_W, LIST_H);

        int totalItems = currentListSize();
        int maxScroll = Math.max(0, totalItems - VISIBLE_ROWS);
        if (listScroll > maxScroll) listScroll = maxScroll;

        if (showingFavorites()) {
            for (int r = 0; r < VISIBLE_ROWS; r++) {
                int idx = listScroll + r;
                if (idx >= boomboxFavorites.size()) break;
                int ry = ly + r * ROW_H + 1;
                int rowH = ROW_H - 1;
                int bg = (isOnlinePlayingOnBoombox() && idx == boomboxFavIndex)
                    ? ModUiTheme.ROW_ACTIVE
                    : (r % 2 == 0 ? ModUiTheme.ROW_EVEN : ModUiTheme.ROW_ODD);
                graphics.fill(lx + 1, ry, rowRight, ry + rowH, bg);
                if (mouseX >= lx + 1 && mouseX < rowRight && mouseY >= ry && mouseY < ry + rowH) {
                    graphics.renderOutline(lx + 1, ry, rowRight - (lx + 1), rowH, ModUiTheme.ACCENT);
                }
            }
        } else {
            List<DiscTrackData> slotList = menu.playlist();
            boolean isCurrent = !slotList.isEmpty() && ClientBoomboxController.isCurrentDisc(slotList);
            int curIdx = isCurrent ? ClientBoomboxController.currentIndex() : 0;
            for (int r = 0; r < VISIBLE_ROWS; r++) {
                int idx = listScroll + r;
                if (idx >= slotList.size()) break;
                int ry = ly + r * ROW_H + 1;
                int rowH = ROW_H - 1;
                int bg = (isCurrent && idx == curIdx)
                    ? ModUiTheme.ROW_ACTIVE
                    : (r % 2 == 0 ? ModUiTheme.ROW_EVEN : ModUiTheme.ROW_ODD);
                graphics.fill(lx + 1, ry, rowRight, ry + rowH, bg);
            }
        }

        RecordPlayerScreen.drawScrollbar(graphics, x + SCROLL_X, ly + 1, SCROLL_W, LIST_H - 2,
            totalItems, VISIBLE_ROWS, listScroll, draggingScroll, mouseX, mouseY);

        // Ползунок громкости
        ModUiTheme.drawBar(graphics, x + VOLUME_LEFT, y + VOLUME_Y, VOLUME_WIDTH, 5, ClientBoomboxController.volume());
        int fill = Math.round((VOLUME_WIDTH - 2) * ClientBoomboxController.volume());
        int knobX = Math.max(x + VOLUME_LEFT, Math.min(x + VOLUME_LEFT + VOLUME_WIDTH - 3, x + VOLUME_LEFT + fill));
        graphics.fill(knobX, y + VOLUME_Y - 2, knobX + 3, y + VOLUME_Y + 7, ModUiTheme.TEXT);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        refreshState();
        super.render(graphics, mouseX, mouseY, partialTick);
        if (!renderTooltips(graphics, mouseX, mouseY)) {
            renderTooltip(graphics, mouseX, mouseY);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, clip(title.getString(), 90), 12, 4, ModUiTheme.PEACH, false);
        String badge = menu.hasAntenna() ? "● Онл" : "○ Офф";
        graphics.drawString(font, badge, imageWidth - 64 - font.width(badge), 4,
            menu.hasAntenna() ? ModUiTheme.MINT : ModUiTheme.MUTED, false);
        if (showingInlineEqualizer()) return;

        int textX = 34;
        int maxInfoW = 180;
        List<DiscTrackData> playlist = menu.playlist();
        boolean isCurrent = !playlist.isEmpty() && ClientBoomboxController.isCurrentDisc(playlist);
        DiscTrackData onlineTrack = (playlist.isEmpty() && menu.hasAntenna()) ? ClientBoomboxController.currentTrack() : null;
        DiscTrackData data = playlist.isEmpty()
            ? onlineTrack
            : (isCurrent && ClientBoomboxController.currentTrack() != null
                ? ClientBoomboxController.currentTrack()
                : playlist.get(0));
        boolean bukkit = BukkitDeviceUi.active(menu);
        boolean onlineOnBoombox = isOnlinePlayingOnBoombox();
        var state = BukkitDeviceUi.state(menu);
        int bukkitIndex = state.getInt("customdiscs:track_index");
        if (onlineOnBoombox) {
            data = ClientBoomboxController.currentTrack();
        } else {
            if (bukkit && playlist.isEmpty()) data = null;
            if (bukkit && bukkitIndex >= 0 && bukkitIndex < playlist.size()) data = playlist.get(bukkitIndex);
            if (state.getBoolean("customdiscs:broadcast")) {
                var air = com.customdiscs.item.BukkitMedia.tracks(state);
                if (!air.isEmpty()) data = air.getFirst();
            }
        }

        if (data == null) {
            graphics.drawString(font, clip(Component.translatable("gui.customdiscs.boombox.empty").getString(), maxInfoW),
                textX, 20, ModUiTheme.TEXT, false);
            graphics.drawString(font, clip(Component.translatable("gui.customdiscs.boombox.empty.hint").getString(), maxInfoW),
                textX, 30, ModUiTheme.MUTED, false);
        } else {
            graphics.drawString(font, clip(data.title(), maxInfoW), textX, 20, ModUiTheme.TEXT, false);
            String artist = data.artist().isBlank()
                ? Component.translatable("gui.customdiscs.boombox.unknown_artist").getString()
                : data.artist();
            String meta = trackMeta(data);
            if (playlist.size() > 1) {
                int idx = bukkit ? bukkitIndex + 1 : isCurrent ? (ClientBoomboxController.currentIndex() + 1) : 1;
                meta = meta + " • " + idx + "/" + playlist.size();
            }
            graphics.drawString(font, clip(artist + " • " + meta, maxInfoW), textX, 30, ModUiTheme.MUTED, false);
        }

        int statusColor = ModUiTheme.MUTED;
        String status = Component.translatable("gui.customdiscs.boombox.status.ready").getString();
        if (data == null) {
            status = Component.translatable("gui.customdiscs.boombox.status.empty").getString();
        } else if (isCurrent && ClientBoomboxController.hasPending()) {
            status = Component.translatable("gui.customdiscs.boombox.status.loading").getString();
            statusColor = ModUiTheme.WARN;
        } else if (((bukkit && !onlineOnBoombox) ? state.getBoolean("customdiscs:paused") : (isCurrent || onlineOnBoombox) && ClientBoomboxController.isPaused(data))) {
            status = Component.translatable("gui.customdiscs.boombox.status.paused").getString();
            statusColor = ModUiTheme.WARN;
        } else if (((bukkit && !onlineOnBoombox) ? state.getBoolean("customdiscs:playing") : (isCurrent || onlineOnBoombox) && ClientBoomboxController.isPlaying(data))) {
            status = Component.translatable("gui.customdiscs.boombox.status.playing").getString();
            statusColor = ModUiTheme.MINT;
        }
        if (menu.hasAntenna() && boomboxNetLoading) {
            status = boomboxNetStatus;
            statusColor = ModUiTheme.WARN;
        } else if (showingFavorites() && statusColor == ModUiTheme.MUTED) {
            status = "Треков: " + boomboxFavorites.size();
        }
        graphics.drawString(font, clip(status, 100), textX, 45, statusColor, false);

        String volText = "Громк: " + Math.round(ClientBoomboxController.volume() * 100.0f) + "%";
        graphics.drawString(font, volText, VOLUME_LEFT, 39, ModUiTheme.MUTED, false);

        // Строки списка треков
        int durRight = SCROLL_X - 4;
        int maxLabelW = durRight - (LIST_X + 4) - 30;
        if (showingFavorites()) {
            for (int r = 0; r < VISIBLE_ROWS; r++) {
                int idx = listScroll + r;
                if (idx >= boomboxFavorites.size()) break;
                TrackProviders.FavoriteTrack t = boomboxFavorites.get(idx);
                int ry = LIST_Y + r * ROW_H + 2;
                String line = (idx + 1) + ". " + t.artist() + " — " + t.title();
                String dur = String.format(Locale.ROOT, "%d:%02d", t.durationSec() / 60, t.durationSec() % 60);
                graphics.drawString(font, clip(line, maxLabelW), LIST_X + 4, ry,
                    (isOnlinePlayingOnBoombox() && idx == boomboxFavIndex) ? ModUiTheme.ACCENT : ModUiTheme.TEXT, false);
                graphics.drawString(font, dur, durRight - font.width(dur), ry, ModUiTheme.MUTED, false);
            }
        } else if (!playlist.isEmpty()) {
            boolean isCur = ClientBoomboxController.isCurrentDisc(playlist);
            int curIdx = isCur ? ClientBoomboxController.currentIndex() : 0;
            for (int r = 0; r < VISIBLE_ROWS; r++) {
                int idx = listScroll + r;
                if (idx >= playlist.size()) break;
                DiscTrackData t = playlist.get(idx);
                int ry = LIST_Y + r * ROW_H + 2;
                String line = (idx + 1) + ". " + t.displayName();
                String dur = String.format(Locale.ROOT, "%d:%02d", t.durationSec() / 60, t.durationSec() % 60);
                graphics.drawString(font, clip(line, maxLabelW), LIST_X + 4, ry,
                    (isCur && idx == curIdx) ? ModUiTheme.ACCENT : ModUiTheme.TEXT, false);
                graphics.drawString(font, dur, durRight - font.width(dur), ry, ModUiTheme.MUTED, false);
            }
        } else {
            String hint = menu.hasAntenna()
                ? "Нажмите VK / Янд / YT / SC или вставьте диск"
                : "Вставьте диск или Антенну связи слева";
            graphics.drawString(font, clip(hint, LIST_W - 14), LIST_X + 5, LIST_Y + 22, ModUiTheme.MUTED, false);
        }
    }

    private boolean renderTooltips(GuiGraphics graphics, int mouseX, int mouseY) {
        int rx = mouseX - leftPos;
        int ry = mouseY - topPos;
        if (!menu.hasAntenna()
            && rx >= BoomboxMenu.ANTENNA_X - 1 && rx <= BoomboxMenu.ANTENNA_X + 16
            && ry >= BoomboxMenu.ANTENNA_Y - 1 && ry <= BoomboxMenu.ANTENNA_Y + 16) {
            graphics.renderTooltip(font, Component.translatable("gui.customdiscs.antenna_slot"), mouseX, mouseY);
            return true;
        }
        if (!menu.hasDisc()
            && rx >= BoomboxMenu.DISC_X - 1 && rx <= BoomboxMenu.DISC_X + 16
            && ry >= BoomboxMenu.DISC_Y - 1 && ry <= BoomboxMenu.DISC_Y + 16) {
            graphics.renderTooltip(font, Component.translatable("gui.customdiscs.disc_slot"), mouseX, mouseY);
            return true;
        }
        if (eqPanel.renderTooltip(graphics, font, mouseX, mouseY)) {
            return true;
        }
        if (!showingInlineEqualizer() && isHoveringVolume(rx, ry)) {
            String line = Component.translatable("gui.customdiscs.boombox.volume.tip").getString();
            graphics.renderTooltip(font, font.split(Component.literal(line), 170), mouseX, mouseY);
            return true;
        }
        return false;
    }

    @Override
    protected boolean hasClickedOutside(double mouseX, double mouseY, int guiLeft, int guiTop, int button) {
        if (eqPanel.contains(mouseX, mouseY)) return false;
        return super.hasClickedOutside(mouseX, mouseY, guiLeft, guiTop, button);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            if (eqPanel.mouseClicked(mouseX, mouseY, button)) {
                return true;
            }
            if (showingInlineEqualizer()) return super.mouseClicked(mouseX, mouseY, button);
            double rx = mouseX - leftPos;
            double ry = mouseY - topPos;
            if (currentListSize() > VISIBLE_ROWS
                && rx >= SCROLL_X - 2 && rx <= SCROLL_X + SCROLL_W + 2
                && ry >= LIST_Y && ry <= LIST_Y + LIST_H) {
                draggingScroll = true;
                applyScrollFromMouse(mouseY);
                return true;
            }
            if (showingFavorites()
                && rx >= LIST_X && rx < SCROLL_X - 2
                && ry >= LIST_Y + 1 && ry < LIST_Y + LIST_H) {
                int idx = listScroll + (int) ((ry - LIST_Y - 1) / ROW_H);
                if (idx >= 0 && idx < boomboxFavorites.size()) {
                    streamFavoriteOnBoombox(idx);
                    return true;
                }
            }
            if (isHoveringVolume(rx, ry)) {
                draggingVolume = true;
                applyVolumeFromMouse(mouseX);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private void streamFavoriteOnBoombox(int index) {
        if (!menu.hasAntenna()) return;
        boolean bukkit = BukkitDeviceUi.active(menu);
        var state = bukkit ? BukkitDeviceUi.state(menu) : null;
        String resolvedId = (bukkit && state != null && state.contains("customdiscs:device"))
            ? state.getString("customdiscs:device") : menu.boomboxId();
        Vec3 bukkitPos = (bukkit && state != null && state.contains("customdiscs:station_x"))
            ? new Vec3(
                state.getInt("customdiscs:station_x") + 0.5,
                state.getInt("customdiscs:station_y") + 0.35,
                state.getInt("customdiscs:station_z") + 0.5)
            : null;
        startFavoriteOnBoomboxStatic(index, resolvedId, bukkit, bukkitPos);
    }

    public static void onOnlineTrackFinished(String boomboxId, boolean bukkit, Vec3 bukkitPos) {
        List<TrackProviders.FavoriteTrack> list = boomboxFavorites;
        if (list.isEmpty()) return;
        int prev = boomboxFavIndex;
        int nextIdx;
        if (ClientBoomboxController.shuffle() && list.size() > 1) {
            nextIdx = RANDOM.nextInt(list.size());
            if (nextIdx == prev) nextIdx = (nextIdx + 1) % list.size();
        } else {
            nextIdx = prev + 1;
            if (nextIdx >= list.size()) {
                nextIdx = ClientBoomboxController.repeat() ? 0 : -1;
            }
        }
        if (nextIdx >= 0) {
            startFavoriteOnBoomboxStatic(nextIdx, boomboxId, bukkit, bukkitPos);
        }
    }

    private static void startFavoriteOnBoomboxStatic(int index, String resolvedId, boolean bukkit, Vec3 bukkitPos) {
        List<TrackProviders.FavoriteTrack> list = boomboxFavorites;
        if (index < 0 || index >= list.size()) return;
        TrackProviders.FavoriteTrack track = list.get(index);
        int prefetchIdx = (!ClientBoomboxController.shuffle() && index + 1 < list.size()) ? (index + 1)
            : (ClientBoomboxController.repeat() && list.size() > 1 ? 0 : -1);
        TrackProviders.FavoriteTrack nextTrack = (prefetchIdx >= 0 && prefetchIdx != index) ? list.get(prefetchIdx) : null;
        boomboxFavIndex = index;
        boomboxNetStatus = "Буферизация: " + track.title();

        OnlineStreamEngine.playAsync(track, nextTrack, ready -> {
            RecordPlayerScreen.stopStationStream();
            ClientBoomboxController.startOnlineStream(ready.data(), ready.stream(), resolvedId, bukkit, bukkitPos);
            boomboxNetStatus = "Играет: " + ready.data().title();
        }, errMsg -> boomboxNetStatus = "Ошибка: " + errMsg);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (eqPanel.mouseDragged(mouseX, mouseY, button)) {
            return true;
        }
        if (draggingVolume && button == 0) {
            applyVolumeFromMouse(mouseX);
            return true;
        }
        if (draggingScroll && button == 0) {
            applyScrollFromMouse(mouseY);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (eqPanel.mouseReleased(button)) {
            return true;
        }
        if (button == 0 && (draggingVolume || draggingScroll)) {
            if (draggingVolume) ClientBoomboxController.saveNow();
            draggingVolume = false;
            draggingScroll = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (eqPanel.mouseScrolled(mouseX, mouseY, scrollY)) {
            return true;
        }
        int total = currentListSize();
        if (!showingInlineEqualizer() && total > VISIBLE_ROWS && scrollY != 0.0) {
            int max = Math.max(0, total - VISIBLE_ROWS);
            listScroll = Math.max(0, Math.min(max, listScroll + (scrollY > 0 ? -1 : 1)));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private void applyScrollFromMouse(double mouseY) {
        int maxScroll = Math.max(0, currentListSize() - VISIBLE_ROWS);
        if (maxScroll == 0) {
            listScroll = 0;
            return;
        }
        double ratio = Math.max(0.0, Math.min(1.0, (mouseY - (topPos + LIST_Y + 4)) / Math.max(1.0, LIST_H - 8)));
        listScroll = (int) Math.round(ratio * maxScroll);
    }

    @Override
    public void removed() {
        ClientBoomboxController.saveNow();
        super.removed();
    }

    private void applyVolumeFromMouse(double mouseX) {
        float value = (float) ((mouseX - (leftPos + VOLUME_LEFT)) / VOLUME_WIDTH);
        ClientBoomboxController.setVolume(value);
    }

    private boolean isHoveringVolume(double relativeX, double relativeY) {
        return relativeX >= VOLUME_LEFT - 4 && relativeX <= VOLUME_LEFT + VOLUME_WIDTH + 4
            && relativeY >= VOLUME_Y - 5 && relativeY <= VOLUME_Y + 11;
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
