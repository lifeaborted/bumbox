package com.customdiscs.ui;

import com.customdiscs.audio.BoomboxSoundInstance;
import com.customdiscs.audio.ClientBoomboxController;
import com.customdiscs.audio.CoverArt;
import com.customdiscs.audio.PureJavaAudioDecoder;
import com.customdiscs.block.RecordPlayerMenu;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.data.TokenStore;
import com.customdiscs.services.TrackProviders;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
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
 * Музыкальная станция (поставленный проигрыватель):
 * - Слот под пластинку (одиночную/многотрековую) или альбом (играет для всех в радиусе 64 бл.)
 * - Встроенная выгрузка избранного из VK и Яндекс Музыки с очередью, скроллом,
 *   Prev/Play-Pause/Next/Shuffle/Repeat и громкостью (воспроизведение через аудиодвижок мода).
 */
public final class RecordPlayerScreen extends AbstractContainerScreen<RecordPlayerMenu> {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");

    private static final int COLOR_PANEL = 0xFF0A1419;
    private static final int COLOR_BORDER = 0xFFB88A43;
    private static final int COLOR_PANEL_INNER = 0xFF14211D;
    private static final int COLOR_ROW_ALT = 0xFF182823;
    private static final int COLOR_ROW_ACTIVE = 0xFF214A44;
    private static final int COLOR_SLOT = 0xFF1A211D;
    private static final int COLOR_TEXT = 0xFFF6EEDC;
    private static final int COLOR_MUTED = 0xFFAEB7A9;
    private static final int COLOR_BRASS = 0xFFE4B75F;
    private static final int COLOR_ACCENT = 0xFF4FE0D1;
    private static final int COLOR_TRACK = 0xFF263B4D;

    private static final int LIST_X = 12;
    private static final int LIST_Y = 72;
    private static final int LIST_W = 336;
    private static final int LIST_ROW_H = 14;
    private static final int LIST_VISIBLE_ROWS = 5;
    private static final int VOLUME_LEFT = 228;
    private static final int VOLUME_WIDTH = 118;
    private static final int VOLUME_Y = 58;

    // Статическое состояние очереди станции — переживает закрытие/повторное открытие окна
    private static final Random RANDOM = new Random();
    private static volatile List<TrackProviders.FavoriteTrack> favorites = List.of();
    private static volatile String activeService = "vk";
    private static volatile int activeFavIndex = -1;
    private static volatile boolean shuffle = false;
    private static volatile boolean loadingFavorites = false;
    private static volatile boolean loadingTrack = false;
    private static volatile String stationStatus = "Выберите сервис и нажмите «Избранное»";
    private static volatile BoomboxSoundInstance streamSound;
    private static volatile DiscTrackData streamData;
    private static volatile boolean streamPaused;

    private int scrollOffset = 0;
    private boolean draggingVolume;
    private Button vkTabBtn;
    private Button yaTabBtn;
    private Button loadBtn;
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

        vkTabBtn = addRenderableWidget(Button.builder(Component.literal("VK"), b -> {
            activeService = "vk";
            loadFavorites();
        }).bounds(x + 40, y + 19, 34, 16).build());

        yaTabBtn = addRenderableWidget(Button.builder(Component.literal("Яндекс"), b -> {
            activeService = "yandex";
            loadFavorites();
        }).bounds(x + 76, y + 19, 50, 16).build());

        loadBtn = addRenderableWidget(Button.builder(Component.literal("Избранное"), b -> loadFavorites())
            .bounds(x + 128, y + 19, 68, 16).build());

        addRenderableWidget(Button.builder(Component.literal("Акк."),
            b -> minecraft.setScreen(new AuthScreen(this)))
            .bounds(x + 198, y + 19, 34, 16).build());

        // Транспорт
        prevBtn = addRenderableWidget(Button.builder(Component.literal("|<"), b -> playAdjacent(-1))
            .bounds(x + 236, y + 19, 22, 16).build());
        playBtn = addRenderableWidget(Button.builder(Component.literal("▶"), b -> togglePauseOrPlay())
            .bounds(x + 260, y + 19, 28, 16).build());
        nextBtn = addRenderableWidget(Button.builder(Component.literal(">|"), b -> playAdjacent(1))
            .bounds(x + 290, y + 19, 22, 16).build());
        shuffleBtn = addRenderableWidget(Button.builder(Component.literal("S"), b -> shuffle = !shuffle)
            .bounds(x + 314, y + 19, 17, 16).build());
        repeatBtn = addRenderableWidget(Button.builder(Component.literal("R"), b -> ClientBoomboxController.toggleRepeat())
            .bounds(x + 333, y + 19, 17, 16).build());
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

    private void togglePauseOrPlay() {
        BoomboxSoundInstance sound = streamSound;
        if (sound != null && !sound.isStopped()) {
            streamPaused = !streamPaused;
            sound.setPaused(streamPaused);
            return;
        }
        if (!favorites.isEmpty()) {
            playFavorite(activeFavIndex >= 0 ? activeFavIndex : 0);
        }
    }

    private void playAdjacent(int delta) {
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
        startFavoriteStatic(index);
    }

    public static void stopStationStream() {
        BoomboxSoundInstance old = streamSound;
        streamSound = null;
        streamData = null;
        streamPaused = false;
        if (old != null) {
            old.markStopped();
            Minecraft.getInstance().getSoundManager().stop(old);
            RadioHud.stopBoombox();
        }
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
                startFavoriteStatic(nextIdx);
            }
        }
    }

    private static void startFavoriteStatic(int index) {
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
                    BoomboxSoundInstance nextSound = new BoomboxSoundInstance(
                        path, 0L, ClientBoomboxController::equalizer, 0.0, 0.0, 0.0
                    );
                    nextSound.setPersonal();
                    nextSound.setBoomboxVolume(ClientBoomboxController.volume());
                    streamSound = nextSound;
                    streamData = data;
                    streamPaused = false;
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
        int w = imageWidth;
        int h = imageHeight;

        g.fill(x, y, x + w, y + h, COLOR_PANEL);
        g.renderOutline(x, y, w, h, COLOR_BORDER);
        g.fill(x + 6, y + 5, x + 9, y + 14, COLOR_BRASS);

        // Верхняя панель станции
        g.fill(x + 8, y + 16, x + w - 8, y + 146, COLOR_PANEL_INNER);
        g.renderOutline(x + 8, y + 16, w - 16, 130, 0xFF3C5B4E);
        g.fill(x + 8, y + 147, x + w - 8, y + 149, COLOR_BRASS);

        // Список треков избранного
        List<TrackProviders.FavoriteTrack> list = favorites;
        int lx = x + LIST_X;
        int ly = y + LIST_Y;
        g.fill(lx, ly, lx + LIST_W, ly + LIST_VISIBLE_ROWS * LIST_ROW_H, 0xFF0E1815);
        for (int row = 0; row < LIST_VISIBLE_ROWS; row++) {
            int idx = scrollOffset + row;
            if (idx >= list.size()) break;
            int ry = ly + row * LIST_ROW_H;
            int bg = idx == activeFavIndex ? COLOR_ROW_ACTIVE : (row % 2 == 0 ? 0xFF101C18 : COLOR_ROW_ALT);
            g.fill(lx + 1, ry, lx + LIST_W - 1, ry + LIST_ROW_H, bg);
            if (mouseX >= lx && mouseX <= lx + LIST_W && mouseY >= ry && mouseY < ry + LIST_ROW_H) {
                g.renderOutline(lx + 1, ry, LIST_W - 2, LIST_ROW_H, COLOR_ACCENT);
            }
        }

        // Ползунок громкости
        int vx = x + VOLUME_LEFT;
        int vy = y + VOLUME_Y;
        g.fill(vx, vy, vx + VOLUME_WIDTH, vy + 5, COLOR_TRACK);
        int fill = Math.round((VOLUME_WIDTH - 2) * ClientBoomboxController.volume());
        g.fill(vx + 1, vy + 1, vx + 1 + fill, vy + 4, 0xFF276C6B);
        int knobX = Math.max(vx, Math.min(vx + VOLUME_WIDTH - 3, vx + fill));
        g.fill(knobX, vy - 2, knobX + 3, vy + 7, COLOR_ACCENT);

        // Слоты (диск/альбом + инвентарь)
        for (Slot slot : menu.slots) {
            int sx = x + slot.x;
            int sy = y + slot.y;
            g.fill(sx - 1, sy - 1, sx + 17, sy + 17, COLOR_SLOT);
            g.renderOutline(sx - 1, sy - 1, 19, 19, 0xFF566B5E);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics g, int mouseX, int mouseY) {
        g.drawString(font, clip(title.getString(), 240), 14, 5, COLOR_TEXT, false);

        // Кнопки статуса
        if (playBtn != null) {
            playBtn.setMessage(Component.literal(streamSound != null && !streamPaused ? "II" : "▶"));
        }
        if (shuffleBtn != null) {
            shuffleBtn.setMessage(Component.literal(shuffle ? "S*" : "S"));
        }
        if (repeatBtn != null) {
            repeatBtn.setMessage(Component.literal(ClientBoomboxController.repeat() ? "R*" : "R"));
        }

        // Информация о текущем треке (онлайн-поток приоритетнее слота)
        DiscTrackData cur = streamData != null ? streamData : menu.discData();
        String nowLine = cur == null
            ? "Диск / альбом не вставлен"
            : cur.displayName();
        List<DiscTrackData> slotList = menu.playlist();
        if (streamData == null && slotList.size() > 1) {
            nowLine = nowLine + " (" + slotList.size() + " трек.)";
        }
        g.drawString(font, clip(nowLine, 180), 40, 41, COLOR_TEXT, false);
        g.drawString(font, clip(stationStatus, 180), 40, 54, COLOR_ACCENT, false);

        String volLabel = "Громк: " + Math.round(ClientBoomboxController.volume() * 100.0f) + "%";
        g.drawString(font, volLabel, VOLUME_LEFT, 45, COLOR_MUTED, false);

        // Строки избранного
        List<TrackProviders.FavoriteTrack> list = favorites;
        if (list.isEmpty()) {
            g.drawString(font, "Нажмите «VK» или «Яндекс» → «Избранное», либо вставьте пластинку/альбом слева",
                LIST_X + 6, LIST_Y + 28, COLOR_MUTED, false);
        } else {
            for (int row = 0; row < LIST_VISIBLE_ROWS; row++) {
                int idx = scrollOffset + row;
                if (idx >= list.size()) break;
                TrackProviders.FavoriteTrack t = list.get(idx);
                int ry = LIST_Y + row * LIST_ROW_H + 3;
                String label = (idx + 1) + ". " + t.artist() + " — " + t.title();
                String dur = String.format(Locale.ROOT, "%d:%02d", t.durationSec() / 60, t.durationSec() % 60);
                g.drawString(font, clip(label, LIST_W - 44), LIST_X + 5, ry,
                    idx == activeFavIndex ? COLOR_ACCENT : COLOR_TEXT, false);
                g.drawString(font, dur, LIST_X + LIST_W - 5 - font.width(dur), ry, COLOR_MUTED, false);
            }
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (loadBtn != null) loadBtn.active = !loadingFavorites;
        if (prevBtn != null) prevBtn.active = !favorites.isEmpty() && !loadingTrack;
        if (nextBtn != null) nextBtn.active = !favorites.isEmpty() && !loadingTrack;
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
            if (rx >= LIST_X && rx <= LIST_X + LIST_W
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
        List<TrackProviders.FavoriteTrack> list = favorites;
        if (list.size() > LIST_VISIBLE_ROWS && scrollY != 0.0) {
            int maxScroll = Math.max(0, list.size() - LIST_VISIBLE_ROWS);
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
