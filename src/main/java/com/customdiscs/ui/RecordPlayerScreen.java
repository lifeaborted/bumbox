package com.customdiscs.ui;

import com.customdiscs.audio.BoomboxSoundInstance;
import com.customdiscs.audio.ClientBoomboxController;
import com.customdiscs.audio.CoverArt;
import com.customdiscs.audio.PureJavaAudioDecoder;
import com.customdiscs.block.RecordPlayerBlockEntity;
import com.customdiscs.block.RecordPlayerMenu;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.data.TokenStore;
import com.customdiscs.network.DiscNetworking;
import com.customdiscs.services.TrackProviders;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * 1×2 Музыкальная станция в единой теме «Ванилла+ Dark»:
 * - Без антенны: проигрывает физические пластинки (одиночные/многотрековые) и альбомы
 *   с полным управлением (|< / ▶-II / >| / S / R).
 * - С антенной связи: открывает стриминг избранного из VK, Яндекс, YouTube и SoundCloud.
 * - Единый контроллер исключает наложение трека с пластинки на трек из сети.
 */
public final class RecordPlayerScreen extends AbstractContainerScreen<RecordPlayerMenu> {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");

    private static final int LIST_X = 12;
    private static final int LIST_Y = 74;
    private static final int LIST_W = 336;
    private static final int LIST_ROW_H = 14;
    private static final int LIST_VISIBLE_ROWS = 5;
    private static final int VOLUME_LEFT = 228;
    private static final int VOLUME_WIDTH = 118;
    private static final int VOLUME_Y = 58;

    private static final Random RANDOM = new Random();
    private static volatile List<TrackProviders.FavoriteTrack> favorites = List.of();
    private static volatile String activeService = "vk";
    private static volatile int activeFavIndex = -1;
    private static volatile boolean shuffle = false;
    private static volatile boolean loadingFavorites = false;
    private static volatile boolean loadingTrack = false;
    private static volatile String stationStatus = "Выберите сервис для загрузки избранного";
    private static volatile BoomboxSoundInstance streamSound;
    private static volatile DiscTrackData streamData;
    private static volatile BlockPos activeStationPos;
    private static volatile boolean streamPaused;
    private static volatile long streamStartedAtMs;
    private static volatile long streamPausedAccumMs;
    private static volatile long streamPausedSinceMs;

    private int scrollOffset = 0;
    private boolean draggingVolume;
    private boolean hadDiscInSlot;
    private Button vkTabBtn;
    private Button yaTabBtn;
    private Button ytTabBtn;
    private Button scTabBtn;
    private Button accBtn;
    private Button prevBtn;
    private Button playBtn;
    private Button nextBtn;
    private Button shuffleBtn;
    private Button repeatBtn;

    public RecordPlayerScreen(RecordPlayerMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = RecordPlayerMenu.GUI_WIDTH;
        this.imageHeight = RecordPlayerMenu.GUI_HEIGHT;
    }

    @Override
    protected void init() {
        super.init();
        int x = leftPos;
        int y = topPos;
        hadDiscInSlot = menu.discData() != null;

        // Вкладки сервисов (активны при наличии антенны)
        vkTabBtn = addRenderableWidget(Button.builder(Component.literal("VK"), b -> selectService("vk"))
            .bounds(x + 40, y + 19, 32, 16).build());
        yaTabBtn = addRenderableWidget(Button.builder(Component.literal("Янд"), b -> selectService("yandex"))
            .bounds(x + 74, y + 19, 36, 16).build());
        ytTabBtn = addRenderableWidget(Button.builder(Component.literal("YT"), b -> selectService("youtube"))
            .bounds(x + 112, y + 19, 28, 16).build());
        scTabBtn = addRenderableWidget(Button.builder(Component.literal("SC"), b -> selectService("soundcloud"))
            .bounds(x + 142, y + 19, 28, 16).build());
        accBtn = addRenderableWidget(Button.builder(Component.literal("Акк."),
            b -> minecraft.setScreen(new AuthScreen(this)))
            .bounds(x + 174, y + 19, 34, 16).build());

        // Единый транспорт (управляет и диском/альбомом, и онлайн-очередью)
        prevBtn = addRenderableWidget(Button.builder(Component.literal("|<"), b -> onPrev())
            .bounds(x + 228, y + 19, 22, 16).build());
        playBtn = addRenderableWidget(Button.builder(Component.literal("▶"), b -> onTogglePause())
            .bounds(x + 252, y + 19, 28, 16).build());
        nextBtn = addRenderableWidget(Button.builder(Component.literal(">|"), b -> onNext())
            .bounds(x + 282, y + 19, 22, 16).build());
        shuffleBtn = addRenderableWidget(Button.builder(Component.literal("S"), b -> onToggleShuffle())
            .bounds(x + 306, y + 19, 19, 16).build());
        repeatBtn = addRenderableWidget(Button.builder(Component.literal("R"), b -> onToggleRepeat())
            .bounds(x + 327, y + 19, 19, 16).build());
    }

    private RecordPlayerBlockEntity blockEntity() {
        return minecraft != null ? menu.blockEntity(minecraft.level) : null;
    }

    private boolean hasAntenna() {
        RecordPlayerBlockEntity be = blockEntity();
        return be != null && be.hasAntenna();
    }

    private boolean isOnlineModeActive() {
        return streamSound != null && !streamSound.isStopped();
    }

    private void selectService(String service) {
        if (!hasAntenna()) return;
        activeService = service;
        loadFavorites();
    }

    private void loadFavorites() {
        if (loadingFavorites) return;
        String service = activeService;
        loadingFavorites = true;
        stationStatus = "Загрузка избранного (" + service.toUpperCase(Locale.ROOT) + ")…";
        Thread.ofVirtual().start(() -> {
            try {
                List<TrackProviders.FavoriteTrack> loaded = TrackProviders.fetchFavorites(service, TokenStore.load(), 100);
                favorites = List.copyOf(loaded);
                activeFavIndex = -1;
                scrollOffset = 0;
                stationStatus = loaded.isEmpty()
                    ? "Список избранного пуст"
                    : "Загружено треков: " + loaded.size() + " — кликните по строке";
            } catch (Exception e) {
                LOGGER.warn("RecordPlayer: failed to load {} favorites: {}", service, e.getMessage());
                stationStatus = "Ошибка: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            } finally {
                loadingFavorites = false;
            }
        });
    }

    private void sendBlockControl(byte action) {
        BlockPos pos = menu.blockPos();
        if (pos != null && !pos.equals(BlockPos.ZERO)) {
            ClientPlayNetworking.send(new DiscNetworking.RecordPlayerControlC2S(pos, action));
        }
    }

    private void onTogglePause() {
        if (isOnlineModeActive()) {
            streamPaused = !streamPaused;
            if (streamPaused) {
                streamPausedSinceMs = System.currentTimeMillis();
            } else if (streamPausedSinceMs > 0L) {
                streamPausedAccumMs += Math.max(0L, System.currentTimeMillis() - streamPausedSinceMs);
                streamPausedSinceMs = 0L;
            }
            streamSound.setPaused(streamPaused);
            return;
        }
        if (menu.discData() != null) {
            stopStationStream();
            sendBlockControl(DiscNetworking.RecordPlayerControlC2S.ACTION_TOGGLE_PAUSE);
            return;
        }
        if (hasAntenna() && !favorites.isEmpty()) {
            playFavorite(activeFavIndex >= 0 ? activeFavIndex : 0);
        }
    }

    private void onPrev() {
        if (isOnlineModeActive()) {
            playAdjacentOnline(-1);
        } else if (menu.discData() != null) {
            stopStationStream();
            sendBlockControl(DiscNetworking.RecordPlayerControlC2S.ACTION_PREV);
        }
    }

    private void onNext() {
        if (isOnlineModeActive()) {
            playAdjacentOnline(1);
        } else if (menu.discData() != null) {
            stopStationStream();
            sendBlockControl(DiscNetworking.RecordPlayerControlC2S.ACTION_NEXT);
        }
    }

    private void onToggleShuffle() {
        shuffle = !shuffle;
        sendBlockControl(DiscNetworking.RecordPlayerControlC2S.ACTION_TOGGLE_SHUFFLE);
    }

    private void onToggleRepeat() {
        ClientBoomboxController.toggleRepeat();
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
        // Останавливаем физическую пластинку на блоке, чтобы треки не накладывались!
        sendBlockControl(DiscNetworking.RecordPlayerControlC2S.ACTION_STOP);
        ClientBoomboxController.stopActive();
        startFavoriteStatic(index, menu.blockPos());
    }

    public static void stopStationStream() {
        BoomboxSoundInstance old = streamSound;
        streamSound = null;
        streamData = null;
        activeStationPos = null;
        streamPaused = false;
        streamStartedAtMs = 0L;
        streamPausedAccumMs = 0L;
        streamPausedSinceMs = 0L;
        if (old != null) {
            old.markStopped();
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

    public static float onlineProgress() {
        DiscTrackData data = streamData;
        if (data == null || streamStartedAtMs <= 0L) return 0.0f;
        long now = streamPaused && streamPausedSinceMs > 0L ? streamPausedSinceMs : System.currentTimeMillis();
        long elapsedMs = Math.max(0L, now - streamStartedAtMs - streamPausedAccumMs);
        int dur = Math.max(1, data.durationSec());
        return Math.max(0.0f, Math.min(1.0f, (elapsedMs / 1000.0f) / dur));
    }

    public static List<String> onlineUpcomingTitles(int count) {
        List<TrackProviders.FavoriteTrack> list = favorites;
        if (list.size() <= 1 || activeFavIndex < 0 || count <= 0) return List.of();
        List<String> out = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            int idx = activeFavIndex + i;
            if (idx >= list.size()) {
                if (!ClientBoomboxController.repeat()) break;
                idx %= list.size();
                if (idx == activeFavIndex) break;
            }
            TrackProviders.FavoriteTrack t = list.get(idx);
            out.add(t.title().isBlank() ? t.artist() : t.title());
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
        sound.setBoomboxVolume(ClientBoomboxController.volume());
        if (sound.decoded() != null && !streamPaused && !mc.getSoundManager().isActive(sound)) {
            List<TrackProviders.FavoriteTrack> list = favorites;
            int prev = activeFavIndex;
            BlockPos pos = activeStationPos;
            stopStationStream();
            if (!list.isEmpty()) {
                int nextIdx;
                if (shuffle && list.size() > 1) {
                    nextIdx = RANDOM.nextInt(list.size());
                    if (nextIdx == prev) nextIdx = (nextIdx + 1) % list.size();
                } else {
                    nextIdx = prev + 1;
                    if (nextIdx >= list.size()) {
                        if (!ClientBoomboxController.repeat()) return;
                        nextIdx = 0;
                    }
                }
                startFavoriteStatic(nextIdx, pos);
            }
        }
    }

    public static void startFavoriteStatic(int index, BlockPos stationPos) {
        List<TrackProviders.FavoriteTrack> list = favorites;
        if (index < 0 || index >= list.size() || loadingTrack) return;
        TrackProviders.FavoriteTrack track = list.get(index);
        activeFavIndex = index;
        loadingTrack = true;
        stationStatus = "Загрузка: " + track.artist() + " — " + track.title();

        Thread.ofVirtual().start(() -> {
            try {
                var resolved = TrackProviders.resolve(track.url(), TokenStore.load());
                PureJavaAudioDecoder.PreparedAudio prepared;
                try (var in = resolved.audioStream()) {
                    prepared = PureJavaAudioDecoder.prepareRawForStorage(in, DiscTrackData.MAX_DURATION_SEC);
                }
                byte[] payload = CoverArt.attach(prepared.vkraBytes(), resolved.artwork());
                String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
                DiscCacheManager.clientCache().put(sha256, payload);
                var path = DiscCacheManager.clientCache().touchAndGet(sha256)
                    .orElseThrow(() -> new IllegalStateException("Не удалось сохранить трек в кэш"));

                DiscTrackData data = new DiscTrackData(
                    sha256, track.url(), resolved.source(),
                    resolved.artist(), resolved.title(),
                    prepared.durationSec(), resolved.labelColor()
                );

                Minecraft.getInstance().execute(() -> {
                    stopStationStream();
                    ClientBoomboxController.stopActive();
                    RecordPlayerCoverTextures.onCacheUpdated(sha256);
                    BoomboxSoundInstance nextSound = new BoomboxSoundInstance(
                        path, 0L, ClientBoomboxController::equalizer, 0.0, 0.0, 0.0
                    );
                    nextSound.setPersonal();
                    nextSound.setBoomboxVolume(ClientBoomboxController.volume());
                    streamSound = nextSound;
                    streamData = data;
                    activeStationPos = stationPos;
                    streamPaused = false;
                    streamStartedAtMs = System.currentTimeMillis();
                    streamPausedAccumMs = 0L;
                    streamPausedSinceMs = 0L;
                    Minecraft.getInstance().getSoundManager().play(nextSound);
                    RadioHud.startBoombox(data, nextSound, 0L);
                    stationStatus = "Играет: " + data.displayName();
                });
            } catch (Exception e) {
                LOGGER.warn("RecordPlayer: failed to stream favorite {}: {}", track.url(), e.getMessage());
                stationStatus = "Ошибка трека: " + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            } finally {
                loadingTrack = false;
            }
        });
    }

    @Override
    protected void renderBg(GuiGraphics g, float partialTick, int mouseX, int mouseY) {
        int x = leftPos;
        int y = topPos;

        ModUiTheme.drawPanel(g, x, y, imageWidth, imageHeight);
        ModUiTheme.drawHeaderAccent(g, x + 6, y + 5, 9, hasAntenna() ? ModUiTheme.ACCENT : ModUiTheme.BRASS);
        ModUiTheme.drawWell(g, x + 8, y + 16, imageWidth - 16, 134);

        // Список треков (онлайн-избранное или треклист вставленного диска/альбома)
        int lx = x + LIST_X;
        int ly = y + LIST_Y;
        int lh = LIST_VISIBLE_ROWS * LIST_ROW_H;
        g.fill(lx, ly, lx + LIST_W, ly + lh, ModUiTheme.TRACK_BG);
        g.renderOutline(lx, ly, LIST_W, lh, ModUiTheme.WELL_LIGHT);

        if (hasAntenna() && !favorites.isEmpty()) {
            List<TrackProviders.FavoriteTrack> list = favorites;
            for (int row = 0; row < LIST_VISIBLE_ROWS; row++) {
                int idx = scrollOffset + row;
                if (idx >= list.size()) break;
                int ry = ly + row * LIST_ROW_H;
                int bg = (isOnlineModeActive() && idx == activeFavIndex) ? ModUiTheme.ROW_ACTIVE
                    : (row % 2 == 0 ? ModUiTheme.ROW_EVEN : ModUiTheme.ROW_ODD);
                g.fill(lx + 1, ry, lx + LIST_W - 1, ry + LIST_ROW_H, bg);
                if (mouseX >= lx && mouseX <= lx + LIST_W && mouseY >= ry && mouseY < ry + LIST_ROW_H) {
                    g.renderOutline(lx + 1, ry, LIST_W - 2, LIST_ROW_H, ModUiTheme.ACCENT);
                }
            }
        } else {
            List<DiscTrackData> slotList = menu.playlist();
            RecordPlayerBlockEntity be = blockEntity();
            int curIdx = be != null ? be.trackIndex() : 0;
            for (int row = 0; row < LIST_VISIBLE_ROWS; row++) {
                int idx = scrollOffset + row;
                if (idx >= slotList.size()) break;
                int ry = ly + row * LIST_ROW_H;
                int bg = (!isOnlineModeActive() && idx == curIdx) ? ModUiTheme.ROW_ACTIVE
                    : (row % 2 == 0 ? ModUiTheme.ROW_EVEN : ModUiTheme.ROW_ODD);
                g.fill(lx + 1, ry, lx + LIST_W - 1, ry + LIST_ROW_H, bg);
            }
        }

        // Ползунок громкости
        ModUiTheme.drawBar(g, x + VOLUME_LEFT, y + VOLUME_Y, VOLUME_WIDTH, 5, ClientBoomboxController.volume());
        int fill = Math.round((VOLUME_WIDTH - 2) * ClientBoomboxController.volume());
        int knobX = Math.max(x + VOLUME_LEFT, Math.min(x + VOLUME_LEFT + VOLUME_WIDTH - 3, x + VOLUME_LEFT + fill));
        g.fill(knobX, y + VOLUME_Y - 2, knobX + 3, y + VOLUME_Y + 7, ModUiTheme.ACCENT);

        // Слоты в едином утопленном стиле
        for (Slot slot : menu.slots) {
            ModUiTheme.drawSlot(g, x + slot.x, y + slot.y);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        RecordPlayerBlockEntity be = blockEntity();
        boolean antenna = hasAntenna();

        g.drawString(font, clip(title.getString(), 180), 12, 5, ModUiTheme.TEXT, false);
        String badge = antenna ? "✦ Антенна (онлайн)" : "Оффлайн (нужна антенна)";
        g.drawString(font, badge, imageWidth - 8 - font.width(badge), 5,
            antenna ? ModUiTheme.ACCENT : ModUiTheme.MUTED, false);

        boolean playingNow = isOnlineModeActive()
            ? !streamPaused
            : (be != null && be.isPlaying() && !be.isPaused());
        if (playBtn != null) playBtn.setMessage(Component.literal(playingNow ? "II" : "▶"));

        boolean shufNow = isOnlineModeActive() ? shuffle : (be != null && be.isShuffle());
        boolean repNow = isOnlineModeActive() ? ClientBoomboxController.repeat() : (be != null && be.isRepeat());
        if (shuffleBtn != null) shuffleBtn.setMessage(Component.literal(shufNow ? "S*" : "S"));
        if (repeatBtn != null) repeatBtn.setMessage(Component.literal(repNow ? "R*" : "R"));

        DiscTrackData cur = isOnlineModeActive() ? streamData : (be != null ? be.trackData() : menu.discData());
        String nowLine = cur == null ? "Диск / альбом не вставлен" : cur.displayName();
        List<DiscTrackData> slotList = menu.playlist();
        if (!isOnlineModeActive() && slotList.size() > 1) {
            int idx = be != null ? (be.trackIndex() + 1) : 1;
            nowLine = nowLine + " (" + idx + "/" + slotList.size() + ")";
        }
        g.drawString(font, clip(nowLine, 180), 40, 41, ModUiTheme.TEXT, false);

        String subLine;
        int subColor = ModUiTheme.ACCENT;
        if (isOnlineModeActive() || loadingFavorites || loadingTrack) {
            subLine = stationStatus;
            if (stationStatus.startsWith("Ошибка")) subColor = ModUiTheme.LIVE;
        } else if (be != null && cur != null) {
            subLine = be.isPaused() ? "Пауза (диск/альбом)"
                : be.isPlaying() ? "Играет для всех рядом (64 бл.)" : "Готово к воспроизведению";
            if (be.isPaused()) subColor = ModUiTheme.WARN;
        } else {
            subLine = antenna ? stationStatus : "Вставьте пластинку/альбом или ПКМ антенной";
            subColor = ModUiTheme.MUTED;
        }
        g.drawString(font, clip(subLine, 180), 40, 54, subColor, false);

        String volLabel = "Громк: " + Math.round(ClientBoomboxController.volume() * 100.0f) + "%";
        g.drawString(font, volLabel, VOLUME_LEFT, 45, ModUiTheme.MUTED, false);

        // Строки списка (с корректным clip — больше не вылезают за рамку!)
        if (antenna && !favorites.isEmpty()) {
            List<TrackProviders.FavoriteTrack> list = favorites;
            for (int row = 0; row < LIST_VISIBLE_ROWS; row++) {
                int idx = scrollOffset + row;
                if (idx >= list.size()) break;
                TrackProviders.FavoriteTrack t = list.get(idx);
                int ry = LIST_Y + row * LIST_ROW_H + 3;
                String label = (idx + 1) + ". " + t.artist() + " — " + t.title();
                String dur = String.format(Locale.ROOT, "%d:%02d", t.durationSec() / 60, t.durationSec() % 60);
                g.drawString(font, clip(label, LIST_W - 44), LIST_X + 5, ry,
                    (isOnlineModeActive() && idx == activeFavIndex) ? ModUiTheme.ACCENT : ModUiTheme.TEXT, false);
                g.drawString(font, dur, LIST_X + LIST_W - 5 - font.width(dur), ry, ModUiTheme.MUTED, false);
            }
        } else if (!slotList.isEmpty()) {
            int curIdx = be != null ? be.trackIndex() : 0;
            for (int row = 0; row < LIST_VISIBLE_ROWS; row++) {
                int idx = scrollOffset + row;
                if (idx >= slotList.size()) break;
                DiscTrackData t = slotList.get(idx);
                int ry = LIST_Y + row * LIST_ROW_H + 3;
                String label = (idx + 1) + ". " + t.displayName();
                String dur = String.format(Locale.ROOT, "%d:%02d", t.durationSec() / 60, t.durationSec() % 60);
                g.drawString(font, clip(label, LIST_W - 44), LIST_X + 5, ry,
                    (!isOnlineModeActive() && idx == curIdx) ? ModUiTheme.ACCENT : ModUiTheme.TEXT, false);
                g.drawString(font, dur, LIST_X + LIST_W - 5 - font.width(dur), ry, ModUiTheme.MUTED, false);
            }
        } else {
            String hint = antenna
                ? "Нажмите VK / Янд / YT / SC для загрузки избранного или вставьте диск"
                : "Оффлайн-режим: вставьте диск/альбом. Для сети установите Антенну связи";
            g.drawString(font, clip(hint, LIST_W - 12), LIST_X + 6, LIST_Y + 30, ModUiTheme.MUTED, false);
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        // Если игрок только что вставил пластинку/альбом в слот — останавливаем онлайн-поток (без наложения!)
        boolean hasDiscNow = menu.discData() != null;
        if (hasDiscNow && !hadDiscInSlot && isOnlineModeActive()) {
            stopStationStream();
        }
        hadDiscInSlot = hasDiscNow;

        boolean antenna = hasAntenna();
        if (vkTabBtn != null) vkTabBtn.active = antenna && !loadingFavorites;
        if (yaTabBtn != null) yaTabBtn.active = antenna && !loadingFavorites;
        if (ytTabBtn != null) ytTabBtn.active = antenna && !loadingFavorites;
        if (scTabBtn != null) scTabBtn.active = antenna && !loadingFavorites;

        boolean hasAnyTrack = isOnlineModeActive() || hasDiscNow || (antenna && !favorites.isEmpty());
        if (playBtn != null) playBtn.active = hasAnyTrack && !loadingTrack;
        if (prevBtn != null) prevBtn.active = (isOnlineModeActive() || menu.playlist().size() > 1) && !loadingTrack;
        if (nextBtn != null) nextBtn.active = (isOnlineModeActive() || menu.playlist().size() > 1) && !loadingTrack;

        super.render(g, mouseX, mouseY, partialTick);
        renderTooltip(g, mouseX, mouseY);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            double rx = mouseX - leftPos;
            double ry = mouseY - topPos;
            if (rx >= VOLUME_LEFT - 4 && rx <= VOLUME_LEFT + VOLUME_WIDTH + 4
                && ry >= VOLUME_Y - 5 && ry <= VOLUME_Y + 11) {
                draggingVolume = true;
                applyVolume(mouseX);
                return true;
            }
            if (hasAntenna() && !favorites.isEmpty()
                && rx >= LIST_X && rx <= LIST_X + LIST_W
                && ry >= LIST_Y && ry < LIST_Y + LIST_VISIBLE_ROWS * LIST_ROW_H) {
                int row = (int) ((ry - LIST_Y) / LIST_ROW_H);
                int idx = scrollOffset + row;
                if (idx >= 0 && idx < favorites.size()) {
                    playFavorite(idx);
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (draggingVolume && button == 0) {
            applyVolume(mouseX);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (draggingVolume && button == 0) {
            draggingVolume = false;
            ClientBoomboxController.saveNow();
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int size = (hasAntenna() && !favorites.isEmpty()) ? favorites.size() : menu.playlist().size();
        if (size > LIST_VISIBLE_ROWS && scrollY != 0.0) {
            int maxScroll = Math.max(0, size - LIST_VISIBLE_ROWS);
            scrollOffset = Math.max(0, Math.min(maxScroll, scrollOffset + (scrollY > 0 ? -1 : 1)));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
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
