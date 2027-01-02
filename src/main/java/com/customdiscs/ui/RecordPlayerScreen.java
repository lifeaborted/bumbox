package com.customdiscs.ui;

import com.customdiscs.audio.BoomboxSoundInstance;
import com.customdiscs.audio.ClientBoomboxController;
import com.customdiscs.audio.LiveAudioClientManager;
import com.customdiscs.audio.LiveAudioTransmitter;
import com.customdiscs.audio.OnlineStreamEngine;
import com.customdiscs.block.RecordPlayerBlock;
import com.customdiscs.block.RecordPlayerBlockEntity;
import com.customdiscs.block.RecordPlayerMenu;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.data.FavoritesCache;
import com.customdiscs.data.TokenStore;
import com.customdiscs.network.DiscNetworking;
import com.customdiscs.services.TrackProviders;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * GUI 2×2 музыкальной станции в едином стиле Vanilla / Deepslate:
 * - основное окно 240×250 со стандартной сеткой инвентаря 18×18 по центру (162px);
 * - слоты пластинки/альбома и съёмной Антенны связи слева;
 * - список треков и вкладки платформ (VK / Янд / YT / SC);
 * - выдвижная боковая панель эквалайзера справа (идентична BoomboxScreen).
 */
public final class RecordPlayerScreen extends AbstractContainerScreen<RecordPlayerMenu> {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");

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
    private static final int LIST_ROW_H = 11;
    private static final int LIST_VISIBLE_ROWS = 5;
    private static final int LIST_H = LIST_VISIBLE_ROWS * LIST_ROW_H + 1;
    private static final int SERVICES_Y = 63;
    private static final int CONTROLS_Y = LIST_Y + LIST_H + 3;
    private static final int SCROLLBAR_W = 6;
    private static final int SCROLLBAR_X = LIST_X + LIST_W - SCROLLBAR_W - 1;

    private static final Random RANDOM = new Random();
    private static volatile List<TrackProviders.FavoriteTrack> favorites = List.of();
    private static volatile String activeService = "vk";
    private static volatile int activeFavIndex = -1;
    private static volatile boolean shuffle = false;
    private static volatile boolean loadingFavorites = false;
    private static volatile String stationStatus = "Выберите сервис для загрузки";
    private static volatile BoomboxSoundInstance streamSound;
    private static volatile DiscTrackData streamData;
    private static volatile BlockPos activeStationPos;
    private static int stationStreamId;
    private static volatile boolean streamPaused;
    private static volatile long streamStartedAtMs;
    private static volatile long streamPausedAccumMs;
    private static volatile long streamPausedSinceMs;

    private final EqualizerSidePanel eqPanel = new EqualizerSidePanel();
    private boolean inlineEqualizer;

    private int scrollOffset = 0;
    private boolean draggingVolume;
    private boolean draggingScroll;
    private boolean hadDiscInSlot;
    private Button eqToggleBtn;
    private Button accHeaderBtn;
    private Button vkTabBtn;
    private Button yaTabBtn;
    private Button ytTabBtn;
    private Button scTabBtn;
    private Button prevBtn;
    private PlaybackButton playBtn;
    private Button nextBtn;
    private PlaybackButton shuffleBtn;
    private PlaybackButton repeatBtn;
    private Button discTabBtn;
    private String catalogService;
    private String catalogStatus = "";
    private List<TrackProviders.FavoriteTrack> catalog = List.of();
    private int catalogRequest;
    private boolean catalogLoading;

    public RecordPlayerScreen(RecordPlayerMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = RecordPlayerMenu.GUI_WIDTH;
        this.imageHeight = RecordPlayerMenu.GUI_HEIGHT;
    }

    @Override
    protected void init() {
        super.init();
        int combinedWidth = imageWidth + EqualizerSidePanel.GAP + EqualizerSidePanel.WIDTH;
        inlineEqualizer = width < combinedWidth + 8;
        int x = leftPos;
        int y = topPos;
        hadDiscInSlot = menu.discData() != null;
        boolean bukkit = BukkitDeviceUi.active(menu);

        accHeaderBtn = addRenderableWidget(Button.builder(
            Component.literal("Акк."), b -> minecraft.setScreen(new AuthScreen(this)))
            .bounds(x + imageWidth - 60, y + 2, 28, 13).build());

        eqToggleBtn = addRenderableWidget(Button.builder(
            Component.literal("EQ"), b -> {
                eqPanel.toggleVisibility();
                leftPos = eqPanel.centerLayout(width, imageWidth, leftPos, children());
                updatePlayerWidgets();
            }).bounds(x + imageWidth - 30, y + 2, 24, 13).build());

        prevBtn = addRenderableWidget(new PlaybackButton(x + 8, y + CONTROLS_Y, 26, PlaybackButton.Icon.PREVIOUS,
            "gui.customdiscs.playback.previous", b -> onPrev()));
        playBtn = addRenderableWidget(new PlaybackButton(x + 36, y + CONTROLS_Y, 54, PlaybackButton.Icon.PLAY,
            "gui.customdiscs.boombox.play", b -> onTogglePause()));
        nextBtn = addRenderableWidget(new PlaybackButton(x + 92, y + CONTROLS_Y, 26, PlaybackButton.Icon.NEXT,
            "gui.customdiscs.playback.next", b -> onNext()));
        shuffleBtn = addRenderableWidget(new PlaybackButton(x + 122, y + CONTROLS_Y, 49, PlaybackButton.Icon.SHUFFLE,
            "gui.customdiscs.playback.shuffle", b -> onToggleShuffle()));
        repeatBtn = addRenderableWidget(new PlaybackButton(x + 173, y + CONTROLS_Y, 49, PlaybackButton.Icon.REPEAT,
            "gui.customdiscs.playback.repeat", b -> onToggleRepeat()));

        int serviceCount = bukkit ? 5 : 4;
        int serviceGap = bukkit ? 1 : 2;
        int serviceWidth = (LIST_W - (serviceCount - 1) * serviceGap) / serviceCount;
        int serviceStep = serviceWidth + serviceGap;
        vkTabBtn = addRenderableWidget(Button.builder(Component.literal("VK"), b -> selectService("vk"))
            .bounds(x + LIST_X, y + SERVICES_Y, serviceWidth, 14).build());
        yaTabBtn = addRenderableWidget(Button.builder(Component.literal("Янд"), b -> selectService("yandex"))
            .bounds(x + LIST_X + serviceStep, y + SERVICES_Y, serviceWidth, 14).build());
        ytTabBtn = addRenderableWidget(Button.builder(Component.literal("YT"), b -> selectService("youtube"))
            .bounds(x + LIST_X + 2 * serviceStep, y + SERVICES_Y, serviceWidth, 14).build());
        scTabBtn = addRenderableWidget(Button.builder(Component.literal("SC"), b -> selectService("soundcloud"))
            .bounds(x + LIST_X + 3 * serviceStep, y + SERVICES_Y, serviceWidth, 14).build());
        discTabBtn = null;
        if (bukkit) {
            discTabBtn = addRenderableWidget(Button.builder(Component.literal("Диск"), button -> closeCatalog())
                .bounds(x + LIST_X + 4 * serviceStep, y + SERVICES_Y, serviceWidth, 14).build());
        }
        updateSourceButtons();

        int eqX = inlineEqualizer ? x + (imageWidth - EqualizerSidePanel.WIDTH) / 2
            : x + imageWidth + EqualizerSidePanel.GAP;
        eqPanel.init(eqX, inlineEqualizer ? y + 16 : y, inlineEqualizer, this::addRenderableWidget);
        leftPos = eqPanel.centerLayout(width, imageWidth, leftPos, children());
        updatePlayerWidgets();
    }

    private boolean showingInlineEqualizer() {
        return inlineEqualizer && eqPanel.isVisible();
    }

    private void updatePlayerWidgets() {
        boolean visible = !showingInlineEqualizer();
        prevBtn.visible = playBtn.visible = nextBtn.visible = shuffleBtn.visible = repeatBtn.visible = visible;
        vkTabBtn.visible = yaTabBtn.visible = ytTabBtn.visible = scTabBtn.visible = visible;
        if (discTabBtn != null) discTabBtn.visible = visible;
    }

    private RecordPlayerBlockEntity blockEntity() {
        return minecraft != null && !BukkitDeviceUi.active(menu) ? menu.blockEntity(minecraft.level) : null;
    }

    private boolean hasAntenna() {
        if (menu.hasAntenna()) return true;
        RecordPlayerBlockEntity be = blockEntity();
        return be != null && be.hasAntenna();
    }

    private BlockPos resolvedStationPos() {
        if (BukkitDeviceUi.active(menu)) {
            var state = BukkitDeviceUi.state(menu);
            if (state.contains("customdiscs:station_x")) {
                return new BlockPos(
                    state.getInt("customdiscs:station_x"),
                    state.getInt("customdiscs:station_y"),
                    state.getInt("customdiscs:station_z")
                );
            }
        }
        return menu.blockPos();
    }

    private boolean isOnlineModeActive() {
        return streamSound != null && !streamSound.isStopped();
    }

    private List<TrackProviders.FavoriteTrack> visibleFavorites() {
        return hasAntenna() ? favorites : List.of();
    }

    private boolean showingFavorites() {
        return hasAntenna() && !favorites.isEmpty();
    }

    private int currentListSize() {
        return showingFavorites() ? visibleFavorites().size() : menu.playlist().size();
    }

    private void updateSourceButtons() {
        boolean bukkit = BukkitDeviceUi.active(menu);
        boolean available = hasAntenna() && (bukkit || !loadingFavorites);
        vkTabBtn.active = yaTabBtn.active = ytTabBtn.active = scTabBtn.active = available;
        if (accHeaderBtn != null) accHeaderBtn.active = true;
        if (discTabBtn != null) discTabBtn.active = showingFavorites();
    }

    private void closeCatalog() {
        ++catalogRequest;
        catalogService = null;
        catalog = List.of();
        catalogLoading = false;
        scrollOffset = 0;
    }

    private void openCatalog(String service) {
        if (catalogLoading && service.equals(catalogService)) return;
        int request = ++catalogRequest;
        catalogService = service;
        FavoritesCache.Entry cached = FavoritesCache.get(service);
        if (!cached.isEmpty()) {
            catalog = cached.tracks();
            scrollOffset = 0;
            catalogStatus = "Треков: " + cached.tracks().size();
            if (!cached.isStale(FavoritesCache.DEFAULT_TTL_MS)) {
                catalogLoading = false;
                return;
            }
        } else {
            catalog = List.of();
            scrollOffset = 0;
            catalogStatus = "Загрузка избранного…";
        }
        catalogLoading = true;
        var client = minecraft;
        Thread.ofVirtual().start(() -> {
            try {
                var entries = List.copyOf(TrackProviders.fetchFavorites(
                    service, TokenStore.load(), TrackProviders.DEFAULT_FAVORITES_LIMIT,
                    partial -> client.execute(() -> {
                        if (request != catalogRequest || !BukkitDeviceUi.active(menu)) return;
                        catalog = partial;
                        catalogStatus = "Загрузка: " + partial.size() + "…";
                    })
                ));
                FavoritesCache.put(service, entries);
                client.execute(() -> {
                    if (request != catalogRequest || !BukkitDeviceUi.active(menu)) return;
                    catalog = entries;
                    catalogLoading = false;
                    catalogStatus = entries.isEmpty() ? "Список избранного пуст" : "Нажми на трек, чтобы открыть его в сервисе";
                });
            } catch (Exception ex) {
                LOGGER.warn("RecordPlayer: could not load {} catalog ({})", service, ex.getClass().getSimpleName());
                client.execute(() -> {
                    if (request != catalogRequest || !BukkitDeviceUi.active(menu)) return;
                    catalogLoading = false;
                    catalogStatus = "Избранное недоступно. Проверь настройки в «Акк.»";
                });
            }
        });
    }

    private void openCatalogTrack(TrackProviders.FavoriteTrack track) {
        try {
            URI uri = URI.create(track.url());
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getRawUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)) return;
            boolean allowed = switch (track.source()) {
                case "vk" -> host.equalsIgnoreCase("vk.com");
                case "yandex" -> host.equalsIgnoreCase("music.yandex.ru");
                case "youtube" -> host.equalsIgnoreCase("www.youtube.com") || host.equalsIgnoreCase("music.youtube.com")
                    || host.equalsIgnoreCase("youtube.com") || host.equalsIgnoreCase("youtu.be");
                case "soundcloud" -> host.equalsIgnoreCase("soundcloud.com") || host.equalsIgnoreCase("www.soundcloud.com");
                default -> false;
            };
            if (allowed) ConfirmLinkScreen.confirmLinkNow(this, uri);
        } catch (IllegalArgumentException ex) {
            catalogStatus = "Ссылка на страницу трека недоступна";
        }
    }

    private void selectService(String service) {
        if (!hasAntenna()) return;
        boolean forceRefresh = service.equalsIgnoreCase(activeService);
        activeService = service;
        FavoritesCache.Entry cached = FavoritesCache.get(service);
        if (!cached.isEmpty()) {
            favorites = cached.tracks();
            activeFavIndex = -1;
            scrollOffset = 0;
            stationStatus = "Треков: " + cached.tracks().size();
            if (!cached.isStale(FavoritesCache.DEFAULT_TTL_MS) && !forceRefresh) {
                return;
            }
        }
        loadFavorites(!cached.isEmpty());
    }

    private void loadFavorites() {
        loadFavorites(false);
    }

    private void loadFavorites(boolean hasCached) {
        if (loadingFavorites) return;
        String service = activeService;
        loadingFavorites = true;
        stationStatus = hasCached
            ? "Обновление: " + favorites.size() + "…"
            : "Загрузка (" + service.toUpperCase(Locale.ROOT) + ")…";
        Thread.ofVirtual().start(() -> {
            try {
                List<TrackProviders.FavoriteTrack> loaded = TrackProviders.fetchFavorites(
                    service, TokenStore.load(), TrackProviders.DEFAULT_FAVORITES_LIMIT,
                    partial -> {
                        if (service.equalsIgnoreCase(activeService)) {
                            favorites = partial;
                            stationStatus = "Загрузка: " + partial.size() + "…";
                        }
                    }
                );
                FavoritesCache.put(service, loaded);
                if (service.equalsIgnoreCase(activeService)) {
                    favorites = List.copyOf(loaded);
                    if (!hasCached) {
                        activeFavIndex = -1;
                        scrollOffset = 0;
                    }
                    stationStatus = loaded.isEmpty()
                        ? "Избранное пусто"
                        : "Треков: " + loaded.size();
                }
            } catch (Exception e) {
                LOGGER.warn("RecordPlayer: failed to load {} favorites: {}", service, e.getMessage());
                stationStatus = "Ошибка: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            } finally {
                loadingFavorites = false;
            }
        });
    }

    private void sendBlockControl(byte action) {
        if (BukkitDeviceUi.send(menu, action)) return;
        BlockPos pos = menu.blockPos();
        if (pos != null && !pos.equals(BlockPos.ZERO)) {
            ClientPlayNetworking.send(new DiscNetworking.RecordPlayerControlC2S(pos, action));
        }
    }

    private void onTogglePause() {
        if (isOnlineModeActive()) {
            toggleOnlinePlayback(activeStationPos != null ? activeStationPos : resolvedStationPos());
            return;
        }
        if (BukkitDeviceUi.send(menu, BukkitDeviceUi.PLAY)) return;
        if (menu.discData() != null) {
            stopStationStream();
            sendBlockControl(DiscNetworking.RecordPlayerControlC2S.ACTION_TOGGLE_PAUSE);
            return;
        }
        if (hasAntenna() && !favorites.isEmpty()) {
            playFavorite(activeFavIndex >= 0 ? activeFavIndex : 0);
        }
    }

    public static void toggleOnlinePlayback(BlockPos pos) {
        if (streamSound == null || streamSound.isStopped()
            || (activeStationPos != null && !activeStationPos.equals(pos))) return;
        setOnlinePlaybackPaused(pos, !streamPaused);
    }

    public static void endStationStream(int streamId) {
        if (streamId == stationStreamId) stopStationStream();
    }

    public static void applyStationPause(int streamId, boolean paused) {
        if (streamId == stationStreamId && activeStationPos != null
            && streamSound != null && !streamSound.isStopped()) {
            setOnlinePlaybackPaused(activeStationPos, paused);
        }
    }

    private static void setOnlinePlaybackPaused(BlockPos pos, boolean paused) {
        if (streamPaused == paused) return;
        streamPaused = paused;
        if (streamPaused) {
            streamPausedSinceMs = System.currentTimeMillis();
        } else if (streamPausedSinceMs > 0L) {
            streamPausedAccumMs += Math.max(0L, System.currentTimeMillis() - streamPausedSinceMs);
            streamPausedSinceMs = 0L;
        }
        streamSound.setPaused(streamPaused);
        Vec3 center = RecordPlayerBlock.stationCenter(Minecraft.getInstance().level, pos);
        LiveAudioClientManager.updateActiveTransmit(
            true, center.x, center.y, center.z, ClientBoomboxController.volume(), streamPaused
        );
    }

    private void onPrev() {
        if (isOnlineModeActive()) {
            playAdjacentOnline(-1);
        } else if (BukkitDeviceUi.send(menu, BukkitDeviceUi.PREV)) {
            return;
        } else if (menu.discData() != null) {
            stopStationStream();
            sendBlockControl(DiscNetworking.RecordPlayerControlC2S.ACTION_PREV);
        }
    }

    private void onNext() {
        if (isOnlineModeActive()) {
            playAdjacentOnline(1);
        } else if (BukkitDeviceUi.send(menu, BukkitDeviceUi.NEXT)) {
            return;
        } else if (menu.discData() != null) {
            stopStationStream();
            sendBlockControl(DiscNetworking.RecordPlayerControlC2S.ACTION_NEXT);
        }
    }

    private void onToggleShuffle() {
        shuffle = !shuffle;
        if (BukkitDeviceUi.send(menu, BukkitDeviceUi.SHUFFLE)) return;
        sendBlockControl(DiscNetworking.RecordPlayerControlC2S.ACTION_TOGGLE_SHUFFLE);
    }

    private void onToggleRepeat() {
        ClientBoomboxController.toggleRepeat();
        if (BukkitDeviceUi.send(menu, BukkitDeviceUi.REPEAT)) return;
        sendBlockControl(DiscNetworking.RecordPlayerControlC2S.ACTION_TOGGLE_REPEAT);
    }

    private void playAdjacentOnline(int delta) {
        List<TrackProviders.FavoriteTrack> list = favorites;
        if (list.isEmpty()) return;
        int next;
        if (shuffle && list.size() > 1) {
            next = RANDOM.nextInt(list.size());
            if (next == activeFavIndex) next = (next + 1) % list.size();
        } else {
            int cur = activeFavIndex < 0 ? 0 : activeFavIndex;
            next = (cur + delta + list.size()) % list.size();
        }
        playFavorite(next);
    }

    private void playFavorite(int index) {
        if (!hasAntenna()) return;
        sendBlockControl(DiscNetworking.RecordPlayerControlC2S.ACTION_STOP);
        ClientBoomboxController.stopActive();
        startFavoriteStatic(index, resolvedStationPos());
    }

    public static void stopStationStream() {
        BoomboxSoundInstance old = streamSound;
        streamSound = null;
        streamData = null;
        activeStationPos = null;
        stationStreamId = 0;
        streamPaused = false;
        streamStartedAtMs = 0L;
        streamPausedAccumMs = 0L;
        streamPausedSinceMs = 0L;
        if (old != null) {
            old.markStopped();
            LiveAudioClientManager.stopTransmit();
            Minecraft.getInstance().getSoundManager().stop(old);
            RadioHud.stopBoombox();
        }
    }

    public static DiscTrackData activeStreamDataFor(BlockPos pos) {
        if (streamSound == null || streamSound.isStopped() || streamData == null) return null;
        if (activeStationPos != null && pos != null && !activeStationPos.equals(pos)) return null;
        return streamData;
    }

    public static boolean isOnlineStreamPlaying() {
        return streamSound != null && !streamSound.isStopped() && !streamPaused;
    }

    public static boolean isOnlineStreamPaused() {
        return streamSound != null && !streamSound.isStopped() && streamPaused;
    }

    public static int activeOnlineTrackNumber() {
        return activeFavIndex >= 0 ? (activeFavIndex + 1) : 0;
    }

    public static int onlineQueueSize() {
        return favorites.size();
    }

    public static float onlineProgress() {
        DiscTrackData data = streamData;
        if (data == null || streamStartedAtMs <= 0L) return 0.0f;
        long now = streamPaused && streamPausedSinceMs > 0L ? streamPausedSinceMs : System.currentTimeMillis();
        long elapsedMs = Math.max(0L, now - streamStartedAtMs - streamPausedAccumMs);
        int dur = Math.max(1, data.durationSec());
        return Math.max(0.0f, Math.min(1.0f, (elapsedMs / 1000.0f) / dur));
    }

    /** Ближайшие count онлайн-треков с абсолютной 1-based нумерацией от начала списка. */
    public static List<RecordPlayerBlockEntity.QueueEntry> onlineUpcomingEntries(int count) {
        List<TrackProviders.FavoriteTrack> list = favorites;
        if (list.size() <= 1 || activeFavIndex < 0 || count <= 0) return List.of();
        List<RecordPlayerBlockEntity.QueueEntry> out = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            int idx = activeFavIndex + i;
            if (idx >= list.size()) {
                if (!ClientBoomboxController.repeat()) break;
                idx %= list.size();
                if (idx == activeFavIndex) break;
            }
            TrackProviders.FavoriteTrack t = list.get(idx);
            String label = t.artist().isBlank() ? t.title() : (t.artist() + " — " + t.title());
            out.add(new RecordPlayerBlockEntity.QueueEntry(idx + 1, label));
        }
        return out;
    }

    public static void tickStation() {
        BoomboxSoundInstance sound = streamSound;
        if (sound == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            stopStationStream();
            return;
        }
        if (activeStationPos != null && mc.level.getBlockEntity(activeStationPos) instanceof RecordPlayerBlockEntity be
            && !be.hasAntenna()) {
            OnlineStreamEngine.cancelAll();
            stopStationStream();
            return;
        }
        sound.setBoomboxVolume(ClientBoomboxController.volume());
        if (activeStationPos != null && !activeStationPos.equals(BlockPos.ZERO)) {
            Vec3 center = RecordPlayerBlock.stationCenter(mc.level, activeStationPos);
            sound.setWorldPosition(center.x, center.y, center.z);
            LiveAudioClientManager.updateActiveTransmit(
                true, center.x, center.y, center.z,
                ClientBoomboxController.volume(), streamPaused
            );
        }
        if (sound.decoded() != null && !streamPaused && !mc.getSoundManager().isActive(sound)) {
            List<TrackProviders.FavoriteTrack> list = favorites;
            int prev = activeFavIndex;
            BlockPos pos = activeStationPos;
            stopStationStream();
            if (!list.isEmpty()) {
                int nextIdx = computeNextIndex(list.size(), prev);
                if (nextIdx >= 0) {
                    startFavoriteStatic(nextIdx, pos);
                }
            }
        }
    }

    private static int computeNextIndex(int size, int current) {
        if (size <= 0) return -1;
        if (shuffle && size > 1) {
            int next = RANDOM.nextInt(size);
            if (next == current) next = (next + 1) % size;
            return next;
        }
        int next = current + 1;
        if (next >= size) {
            return ClientBoomboxController.repeat() ? 0 : -1;
        }
        return next;
    }

    public static void startFavoriteStatic(int index, BlockPos stationPos) {
        List<TrackProviders.FavoriteTrack> list = favorites;
        if (index < 0 || index >= list.size()) return;
        TrackProviders.FavoriteTrack track = list.get(index);
        int prefetchIdx = (!shuffle && index + 1 < list.size()) ? (index + 1)
            : (ClientBoomboxController.repeat() && list.size() > 1 ? 0 : -1);
        TrackProviders.FavoriteTrack nextTrack = (prefetchIdx >= 0 && prefetchIdx != index) ? list.get(prefetchIdx) : null;

        activeFavIndex = index;
        stationStatus = "Буферизация: " + track.artist() + " — " + track.title();

        OnlineStreamEngine.playAsync(track, nextTrack, ready -> {
            stopStationStream();
            ClientBoomboxController.stopActive();
            Vec3 center = RecordPlayerBlock.stationCenter(Minecraft.getInstance().level, stationPos);
            LiveAudioTransmitter tx = LiveAudioClientManager.beginStationTransmit(
                stationPos, center, ready.data(), ClientBoomboxController.volume()
            );
            stationStreamId = tx.streamId();
            tx.setStationQueue(com.customdiscs.audio.BukkitStationState.queue(
                stationStreamId, activeOnlineTrackNumber(), onlineQueueSize(), onlineUpcomingEntries(5)));
            BoomboxSoundInstance nextSound = new BoomboxSoundInstance(
                () -> ready.stream(), ClientBoomboxController::equalizer, tx, DiscNetworking.STATION_AUDIO_RADIUS
            );
            if (stationPos != null && !stationPos.equals(BlockPos.ZERO)) {
                nextSound.setWorldPosition(center.x, center.y, center.z);
            } else {
                nextSound.setPersonal();
            }
            nextSound.setBoomboxVolume(ClientBoomboxController.volume());
            streamSound = nextSound;
            streamData = ready.data();
            activeStationPos = stationPos;
            streamPaused = false;
            streamStartedAtMs = System.currentTimeMillis();
            streamPausedAccumMs = 0L;
            streamPausedSinceMs = 0L;
            Minecraft.getInstance().getSoundManager().play(nextSound);
            RadioHud.startBoombox(ready.data(), nextSound, 0L);
            stationStatus = "Играет: " + ready.data().displayName();
        }, errMsg -> stationStatus = "Ошибка трека: " + errMsg);
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        int x = leftPos;
        int y = topPos;

        ModUiTheme.drawPanel(g, x, y, imageWidth, imageHeight);
        ModUiTheme.drawHeaderAccent(g, x + 6, y + 4, 9, hasAntenna() ? ModUiTheme.ACCENT : ModUiTheme.BRASS);
        if (!showingInlineEqualizer()) drawPlaybackBackground(g, x, y, mouseX, mouseY);

        for (Slot slot : menu.slots) {
            ModUiTheme.drawSlot(g, x + slot.x, y + slot.y);
        }
        int antX = x + RecordPlayerMenu.ANTENNA_X - 1;
        int antY = y + RecordPlayerMenu.ANTENNA_Y - 1;
        g.renderOutline(antX, antY, 18, 18, hasAntenna() ? ModUiTheme.ACCENT : ModUiTheme.BRASS);
        eqPanel.render(g, font, mouseX, mouseY);
    }

    private void drawPlaybackBackground(GuiGraphics g, int x, int y, int mouseX, int mouseY) {
        ModUiTheme.drawWell(g, x + INFO_WELL_X, y + INFO_WELL_Y, INFO_WELL_W, INFO_WELL_H);

        // Список треков
        int lx = x + LIST_X;
        int ly = y + LIST_Y;
        ModUiTheme.drawWell(g, lx, ly, LIST_W, LIST_H);

        int totalItems = currentListSize();
        int rowRight = x + SCROLLBAR_X - 2;
        int maxScroll = Math.max(0, totalItems - LIST_VISIBLE_ROWS);
        if (scrollOffset > maxScroll) scrollOffset = maxScroll;

        if (showingFavorites()) {
            List<TrackProviders.FavoriteTrack> list = visibleFavorites();
            for (int row = 0; row < LIST_VISIBLE_ROWS; row++) {
                int idx = scrollOffset + row;
                if (idx >= list.size()) break;
                int ry = ly + row * LIST_ROW_H + 1;
                int rowH = LIST_ROW_H - 1;
                int bg = (isOnlineModeActive() && idx == activeFavIndex) ? ModUiTheme.ROW_ACTIVE
                    : (row % 2 == 0 ? ModUiTheme.ROW_EVEN : ModUiTheme.ROW_ODD);
                g.fill(lx + 1, ry, rowRight, ry + rowH, bg);
                if (mouseX >= lx + 1 && mouseX < rowRight && mouseY >= ry && mouseY < ry + rowH) {
                    g.renderOutline(lx + 1, ry, rowRight - (lx + 1), rowH, ModUiTheme.ACCENT);
                }
            }
        } else {
            List<DiscTrackData> slotList = menu.playlist();
            RecordPlayerBlockEntity be = blockEntity();
            int curIdx = be != null ? be.trackIndex() : BukkitDeviceUi.state(menu).getInt("customdiscs:track_index");
            for (int row = 0; row < LIST_VISIBLE_ROWS; row++) {
                int idx = scrollOffset + row;
                if (idx >= slotList.size()) break;
                int ry = ly + row * LIST_ROW_H + 1;
                int rowH = LIST_ROW_H - 1;
                int bg = (!isOnlineModeActive() && idx == curIdx) ? ModUiTheme.ROW_ACTIVE
                    : (row % 2 == 0 ? ModUiTheme.ROW_EVEN : ModUiTheme.ROW_ODD);
                g.fill(lx + 1, ry, rowRight, ry + rowH, bg);
            }
        }

        drawScrollbar(g, x + SCROLLBAR_X, ly + 1, SCROLLBAR_W, LIST_H - 2,
            totalItems, LIST_VISIBLE_ROWS, scrollOffset, draggingScroll, mouseX, mouseY);

        // Ползунок громкости
        ModUiTheme.drawBar(g, x + VOLUME_LEFT, y + VOLUME_Y, VOLUME_WIDTH, 5, ClientBoomboxController.volume());
        int fill = Math.round((VOLUME_WIDTH - 2) * ClientBoomboxController.volume());
        int knobX = Math.max(x + VOLUME_LEFT, Math.min(x + VOLUME_LEFT + VOLUME_WIDTH - 3, x + VOLUME_LEFT + fill));
        g.fill(knobX, y + VOLUME_Y - 2, knobX + 3, y + VOLUME_Y + 7, ModUiTheme.TEXT);
    }

    static void drawScrollbar(GuiGraphics g, int sx, int sy, int sw, int sh,
                              int totalItems, int visibleRows, int offset,
                              boolean dragging, int mouseX, int mouseY) {
        g.fill(sx, sy, sx + sw, sy + sh, ModUiTheme.WELL_DARK);
        if (totalItems <= visibleRows) {
            g.fill(sx + 1, sy + 1, sx + sw - 1, sy + sh - 1, 0xFF2B2B2E);
            return;
        }
        int maxScroll = totalItems - visibleRows;
        int thumbH = Math.max(10, Math.round(sh * (visibleRows / (float) totalItems)));
        int travel = Math.max(1, sh - thumbH);
        int thumbY = sy + Math.round(travel * (offset / (float) maxScroll));
        boolean hover = mouseX >= sx - 1 && mouseX <= sx + sw + 1 && mouseY >= thumbY && mouseY <= thumbY + thumbH;
        int color = (dragging || hover) ? ModUiTheme.ACCENT : ModUiTheme.BEVEL_LIGHT;
        g.fill(sx + 1, thumbY, sx + sw - 1, thumbY + thumbH, color);
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        RecordPlayerBlockEntity be = blockEntity();
        boolean bukkit = BukkitDeviceUi.active(menu);
        boolean antenna = hasAntenna();

        g.drawString(font, clip(title.getString(), 90), 12, 4, ModUiTheme.PEACH, false);
        String badge = antenna ? "● Онл" : "○ Офф";
        g.drawString(font, badge, imageWidth - 64 - font.width(badge), 4,
            antenna ? ModUiTheme.MINT : ModUiTheme.MUTED, false);
        if (showingInlineEqualizer()) return;

        var state = BukkitDeviceUi.state(menu);
        int trackIndex = state.getInt("customdiscs:track_index");
        boolean playingNow = bukkit ? state.getBoolean("customdiscs:playing") : isOnlineModeActive()
            ? !streamPaused
            : (be != null && be.isPlaying() && !be.isPaused());
        playBtn.show(playingNow ? PlaybackButton.Icon.PAUSE : PlaybackButton.Icon.PLAY,
            playingNow ? "gui.customdiscs.boombox.pause" : "gui.customdiscs.boombox.play");

        boolean shufNow = bukkit ? state.getBoolean("customdiscs:shuffle") : isOnlineModeActive() ? shuffle : (be != null && be.isShuffle());
        boolean repNow = bukkit ? state.getBoolean("customdiscs:repeat") : isOnlineModeActive() ? ClientBoomboxController.repeat() : (be != null && be.isRepeat());
        shuffleBtn.setSelected(shufNow);
        repeatBtn.setSelected(repNow);

        DiscTrackData cur = isOnlineModeActive() ? streamData : (be != null ? be.trackData() : menu.discData());
        if (bukkit && trackIndex >= 0 && trackIndex < menu.playlist().size()) cur = menu.playlist().get(trackIndex);
        boolean broadcast = state.getBoolean("customdiscs:broadcast");
        if (broadcast) {
            var onAir = com.customdiscs.item.BukkitMedia.tracks(state);
            if (!onAir.isEmpty()) cur = onAir.getFirst();
        }
        String nowLine = cur == null ? "Диск / альбом не вставлен" : cur.displayName();
        List<DiscTrackData> slotList = menu.playlist();
        if (!broadcast && !isOnlineModeActive() && slotList.size() > 1) {
            int idx = be != null ? (be.trackIndex() + 1) : trackIndex + 1;
            nowLine = nowLine + " (" + idx + "/" + slotList.size() + ")";
        } else if (isOnlineModeActive() && !favorites.isEmpty() && activeFavIndex >= 0) {
            nowLine = "#" + (activeFavIndex + 1) + " " + nowLine;
        }
        g.drawString(font, clip(nowLine, 180), 34, 19, ModUiTheme.TEXT, false);

        String metaLine = cur == null
            ? (antenna ? "Антенна подключена" : "Вставьте диск или антенну")
            : (cur.artist().isBlank() ? cur.source().toUpperCase(Locale.ROOT)
                : (cur.artist() + " • " + cur.source().toUpperCase(Locale.ROOT)));
        g.drawString(font, clip(metaLine, 180), 34, 29, ModUiTheme.MUTED, false);

        String subLine;
        int subColor = ModUiTheme.ACCENT;
        if (isOnlineModeActive() || loadingFavorites || stationStatus.startsWith("Буферизация") || stationStatus.startsWith("Ошибка")) {
            subLine = stationStatus;
            if (stationStatus.startsWith("Ошибка")) subColor = ModUiTheme.LIVE;
            else if (stationStatus.startsWith("Буферизация")) subColor = ModUiTheme.WARN;
        } else if (broadcast) {
            subLine = playingNow ? "Антенна передаёт эфир (64 бл.)" : "Эфир на паузе";
        } else if (bukkit && cur != null) {
            subLine = state.getBoolean("customdiscs:paused") ? "Пауза (диск/альбом)"
                : playingNow ? "Играет для всех рядом (64 бл.)" : "Готово к воспроизведению";
        } else if (be != null && cur != null) {
            subLine = be.isPaused() ? "Пауза"
                : be.isPlaying() ? "Играет (64 бл.)" : "Готово";
            if (be.isPaused()) subColor = ModUiTheme.WARN;
        } else {
            subLine = antenna ? stationStatus : "Оффлайн-режим";
            subColor = ModUiTheme.MUTED;
        }
        if (bukkit && showingFavorites() && !catalog.isEmpty()) subLine = catalogStatus;
        g.drawString(font, clip(subLine, 100), 34, 45, subColor, false);

        String volLabel = "Громк: " + Math.round(ClientBoomboxController.volume() * 100.0f) + "%";
        g.drawString(font, volLabel, VOLUME_LEFT, 39, ModUiTheme.MUTED, false);

        int durRight = SCROLLBAR_X - 4;
        int labelMaxW = durRight - (LIST_X + 4) - 30;

        if (showingFavorites()) {
            List<TrackProviders.FavoriteTrack> list = visibleFavorites();
            for (int row = 0; row < LIST_VISIBLE_ROWS; row++) {
                int idx = scrollOffset + row;
                if (idx >= list.size()) break;
                TrackProviders.FavoriteTrack t = list.get(idx);
                int ry = LIST_Y + row * LIST_ROW_H + 2;
                String label = (idx + 1) + ". " + t.artist() + " — " + t.title();
                String dur = String.format(Locale.ROOT, "%d:%02d", t.durationSec() / 60, t.durationSec() % 60);
                g.drawString(font, clip(label, labelMaxW), LIST_X + 4, ry,
                    (isOnlineModeActive() && idx == activeFavIndex) ? ModUiTheme.ACCENT : ModUiTheme.TEXT, false);
                g.drawString(font, dur, durRight - font.width(dur), ry, ModUiTheme.MUTED, false);
            }
            if (bukkit && list.isEmpty()) {
                g.drawString(font, clip(catalogStatus, LIST_W - 18), LIST_X + 6, LIST_Y + 30, ModUiTheme.MUTED, false);
            }
        } else if (!slotList.isEmpty()) {
            int curIdx = be != null ? be.trackIndex() : trackIndex;
            for (int row = 0; row < LIST_VISIBLE_ROWS; row++) {
                int idx = scrollOffset + row;
                if (idx >= slotList.size()) break;
                DiscTrackData t = slotList.get(idx);
                int ry = LIST_Y + row * LIST_ROW_H + 2;
                String label = (idx + 1) + ". " + t.displayName();
                String dur = String.format(Locale.ROOT, "%d:%02d", t.durationSec() / 60, t.durationSec() % 60);
                g.drawString(font, clip(label, labelMaxW), LIST_X + 4, ry,
                    (!isOnlineModeActive() && idx == curIdx) ? ModUiTheme.ACCENT : ModUiTheme.TEXT, false);
                g.drawString(font, dur, durRight - font.width(dur), ry, ModUiTheme.MUTED, false);
            }
        } else {
            String hint = hasAntenna()
                ? "Нажмите VK / Янд / YT / SC или вставьте диск"
                : "Вставьте диск или Антенну связи слева";
            g.drawString(font, clip(hint, LIST_W - 14), LIST_X + 5, LIST_Y + 22, ModUiTheme.MUTED, false);
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        BukkitDeviceUi.sync(menu);
        boolean hasDiscNow = menu.discData() != null;
        if (hasDiscNow && !hadDiscInSlot && isOnlineModeActive()) {
            stopStationStream();
        }
        hadDiscInSlot = hasDiscNow;

        boolean bukkit = BukkitDeviceUi.active(menu);
        boolean antenna = hasAntenna();
        if (!antenna && isOnlineModeActive()) {
            OnlineStreamEngine.cancelAll();
            stopStationStream();
        }
        if (bukkit && !antenna && catalogService != null) closeCatalog();
        updateSourceButtons();
        boolean broadcast = BukkitDeviceUi.state(menu).getBoolean("customdiscs:broadcast");
        boolean hasAnyTrack = broadcast || isOnlineModeActive() || hasDiscNow || (!bukkit && antenna && !favorites.isEmpty());
        if (playBtn != null) playBtn.active = hasAnyTrack;
        if (prevBtn != null) prevBtn.active = isOnlineModeActive() || menu.playlist().size() > 1;
        if (nextBtn != null) nextBtn.active = isOnlineModeActive() || menu.playlist().size() > 1;
        if (eqToggleBtn != null) {
            eqToggleBtn.setMessage(Component.literal(eqPanel.isVisible() ? "EQ<" : "EQ>"));
        }
        eqPanel.syncWidgets();

        super.render(g, mouseX, mouseY, partialTick);
        if (!eqPanel.renderTooltip(g, font, mouseX, mouseY)) {
            if (!menu.hasAntenna() && isHoveringSlot(mouseX, mouseY, RecordPlayerMenu.ANTENNA_X, RecordPlayerMenu.ANTENNA_Y)) {
                g.renderTooltip(font, Component.translatable("gui.customdiscs.antenna_slot"), mouseX, mouseY);
            } else if (menu.discData() == null && isHoveringSlot(mouseX, mouseY, RecordPlayerMenu.DISC_X, RecordPlayerMenu.DISC_Y)) {
                g.renderTooltip(font, Component.translatable("gui.customdiscs.disc_slot"), mouseX, mouseY);
            } else {
                renderTooltip(g, mouseX, mouseY);
            }
        }
    }

    private boolean isHoveringSlot(int mouseX, int mouseY, int slotX, int slotY) {
        int rx = mouseX - leftPos;
        int ry = mouseY - topPos;
        return rx >= slotX - 1 && rx <= slotX + 16 && ry >= slotY - 1 && ry <= slotY + 16;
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
            if (rx >= VOLUME_LEFT - 4 && rx <= VOLUME_LEFT + VOLUME_WIDTH + 4
                && ry >= VOLUME_Y - 5 && ry <= VOLUME_Y + 11) {
                draggingVolume = true;
                applyVolume(mouseX);
                return true;
            }
            if (currentListSize() > LIST_VISIBLE_ROWS
                && rx >= SCROLLBAR_X - 2 && rx <= SCROLLBAR_X + SCROLLBAR_W + 2
                && ry >= LIST_Y && ry <= LIST_Y + LIST_H) {
                draggingScroll = true;
                applyScrollFromMouse(mouseY);
                return true;
            }
            if (hasAntenna() && !favorites.isEmpty()
                && rx >= LIST_X && rx < SCROLLBAR_X - 2
                && ry >= LIST_Y + 1 && ry < LIST_Y + LIST_H) {
                int row = (int) ((ry - LIST_Y - 1) / LIST_ROW_H);
                int idx = scrollOffset + row;
                if (idx >= 0 && idx < favorites.size()) {
                    playFavorite(idx);
                    return true;
                }
            }
            if (BukkitDeviceUi.active(menu) && rx >= LIST_X && rx < SCROLLBAR_X - 2
                && ry >= LIST_Y + 1 && ry < LIST_Y + LIST_H) {
                int index = scrollOffset + (int) ((ry - LIST_Y - 1) / LIST_ROW_H);
                if (index < menu.playlist().size()) return BukkitDeviceUi.send(menu, BukkitDeviceUi.SELECT, index);
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (eqPanel.mouseDragged(mouseX, mouseY, button)) {
            return true;
        }
        if (draggingVolume && button == 0) {
            applyVolume(mouseX);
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
        int size = currentListSize();
        if (!showingInlineEqualizer() && size > LIST_VISIBLE_ROWS && scrollY != 0.0) {
            int maxScroll = Math.max(0, size - LIST_VISIBLE_ROWS);
            scrollOffset = Math.max(0, Math.min(maxScroll, scrollOffset + (scrollY > 0 ? -1 : 1)));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private void applyScrollFromMouse(double mouseY) {
        int size = currentListSize();
        int maxScroll = Math.max(0, size - LIST_VISIBLE_ROWS);
        if (maxScroll == 0) {
            scrollOffset = 0;
            return;
        }
        double ratio = Math.max(0.0, Math.min(1.0, (mouseY - (topPos + LIST_Y + 4)) / Math.max(1.0, LIST_H - 8)));
        scrollOffset = (int) Math.round(ratio * maxScroll);
    }

    private void applyVolume(double mouseX) {
        float v = (float) ((mouseX - (leftPos + VOLUME_LEFT)) / VOLUME_WIDTH);
        ClientBoomboxController.setVolume(v);
        if (streamSound != null) streamSound.setBoomboxVolume(ClientBoomboxController.volume());
    }

    private String clip(String text, int maxWidth) {
        if (text == null) return "";
        if (font.width(text) <= maxWidth) return text;
        return font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("…"))) + "…";
    }
}
