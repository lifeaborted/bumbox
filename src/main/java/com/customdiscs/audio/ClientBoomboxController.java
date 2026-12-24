package com.customdiscs.audio;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.network.DiscNetworking;
import com.customdiscs.ui.RadioHud;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Клиентский проигрыватель бумбокса: проигрывает пластинку из инвентаря, даже
 * когда GUI закрыт или предмет перекладывается между слотами.
 */
public final class ClientBoomboxController {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private static final long REVISION_STEP = 1L;
    private static final int INVENTORY_GRACE_TICKS = 40;

    private static boolean initialized;
    private static long revision;
    private static EqualizerState equalizer = EqualizerState.defaults();
    private static float volume = BoomboxSettings.DEFAULT_VOLUME;
    private static boolean repeat;
    private static boolean dirty;
    private static int idleSaveTicks;

    private static Session session;
    private static Pending pending;

    private ClientBoomboxController() {}

    private static final class Session {
        final DiscTrackData data;
        final BoomboxSoundInstance sound;
        boolean paused;
        int inventoryGraceTicks = INVENTORY_GRACE_TICKS;
        int activeGraceTicks = 20;
        int loadingGraceTicks = 1200;

        Session(DiscTrackData data, BoomboxSoundInstance sound) {
            this.data = data;
            this.sound = sound;
        }
    }

    private record Pending(DiscTrackData data) {}

    public static void initialize() {
        if (initialized) return;
        initialized = true;
        BoomboxSettings.Snapshot snapshot = BoomboxSettings.load(settingsPath());
        revision = snapshot.equalizer().revision();
        equalizer = snapshot.equalizer();
        volume = snapshot.volume();
        repeat = snapshot.repeat();
    }

    private static Path settingsPath() {
        return FabricLoader.getInstance().getConfigDir()
            .resolve("customdiscs").resolve("boombox.json");
    }

    private static long nextRevision() {
        return ++revision * REVISION_STEP;
    }

    public static EqualizerState equalizer() {
        initialize();
        return equalizer;
    }

    public static float volume() {
        initialize();
        return volume;
    }

    public static boolean repeat() {
        initialize();
        return repeat;
    }

    public static void setRepeat(boolean value) {
        initialize();
        if (repeat == value) return;
        repeat = value;
        markDirty();
    }

    public static void toggleRepeat() {
        setRepeat(!repeat());
    }

    public static void setEnabled(boolean enabled) {
        initialize();
        equalizer = equalizer.withEnabled(enabled, nextRevision());
        markDirty();
    }

    public static void toggleEnabled() {
        setEnabled(!equalizer().enabled());
    }

    public static void setBandGain(int band, float gainDb) {
        initialize();
        EqualizerState next = equalizer.withBandGain(band, Math.round(gainDb), nextRevision());
        if (next != equalizer) {
            equalizer = next;
            markDirty();
        }
    }

    public static void applyPreset(EqualizerPresets.Preset preset) {
        initialize();
        equalizer = equalizer.withPreset(preset, nextRevision());
        markDirty();
    }

    public static void cyclePreset() {
        applyPreset(EqualizerPresets.next(equalizer().preset()));
    }

    public static void setVolume(float value) {
        initialize();
        float clamped = Math.max(0.0f, Math.min(1.0f, value));
        if (Math.abs(clamped - volume) < 0.0005f) return;
        volume = clamped;
        BoomboxSoundInstance sound = session == null ? null : session.sound;
        if (sound != null) sound.setBoomboxVolume(volume);
        markDirty();
    }

    private static void markDirty() {
        dirty = true;
        idleSaveTicks = 0;
    }

    public static void saveNow() {
        if (!initialized || !dirty) return;
        try {
            BoomboxSettings.save(settingsPath(), equalizer, volume, repeat);
            dirty = false;
            idleSaveTicks = 0;
        } catch (IOException ex) {
            LOGGER.warn("Не удалось сохранить настройки бумбокса в {}", settingsPath(), ex);
        }
    }

    public static boolean hasPending() {
        return pending != null;
    }

    /** true, если сейчас звучит/загружается или стоит на паузе именно этот трек. */
    public static boolean isCurrent(DiscTrackData data) {
        if (data == null) return false;
        if (session != null && session.data.sha256().equals(data.sha256())) return true;
        return pending != null && pending.data().sha256().equals(data.sha256());
    }

    public static boolean isPlaying(DiscTrackData data) {
        return session != null && !session.paused && data != null
            && session.data.sha256().equals(data.sha256());
    }

    public static boolean isPaused(DiscTrackData data) {
        return session != null && session.paused && data != null
            && session.data.sha256().equals(data.sha256());
    }

    public static void togglePlayback(DiscTrackData data) {
        initialize();
        if (data == null) return;
        if (session != null && session.data.sha256().equals(data.sha256())) {
            boolean pause = !session.paused;
            session.paused = pause;
            session.sound.setPaused(pause);
            return;
        }
        stopActive();
        var cached = DiscCacheManager.clientCache().touchAndGet(data.sha256());
        if (cached.isPresent()) {
            startNow(data, cached.get());
        } else {
            pending = new Pending(data);
            ClientPlayNetworking.send(new DiscNetworking.RequestAudioC2S(data.sha256()));
        }
    }

    /** Вызывается из общего клиентского обработчика DownloadChunkS2C. */
    public static void onFileDownloaded(String sha256) {
        if (pending == null || !pending.data().sha256().equals(sha256)) return;
        DiscTrackData data = pending.data();
        pending = null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        DiscCacheManager.clientCache().touchAndGet(sha256)
            .ifPresent(path -> startNow(data, path));
    }

    private static void startNow(DiscTrackData data, Path path) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        BoomboxSoundInstance sound = new BoomboxSoundInstance(
            path, 0L, ClientBoomboxController::equalizer, 0.0, 0.0, 0.0
        );
        sound.setBoomboxVolume(volume);
        session = new Session(data, sound);
        mc.getSoundManager().play(sound);
        RadioHud.startBoombox(data, sound, 0L);
    }

    public static void stopActive() {
        pending = null;
        RadioHud.stopBoombox();
        if (session != null) {
            BoomboxSoundInstance sound = session.sound;
            session = null;
            sound.markStopped();
            Minecraft.getInstance().getSoundManager().stop(sound);
        }
    }

    /**
     * При смене/извлечении пластинки в открытом GUI останавливает несовпавший
     * трек. Закрытие GUI при этом НЕ останавливает музыку.
     */
    public static void onDiscChanged(DiscTrackData data) {
        if (session != null && (data == null || !session.data.sha256().equals(data.sha256()))) {
            stopActive();
        } else if (pending != null && (data == null || !pending.data().sha256().equals(data.sha256()))) {
            pending = null;
        }
    }

    public static void tick() {
        initialize();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            if (session != null || pending != null) stopActive();
            return;
        }

        if (session != null) {
            if (!mc.getSoundManager().isActive(session.sound)) {
                if (session.sound.decoded() == null) {
                    // VKRA декодируется целиком в фоне; ждём поток до 60 секунд.
                    if (--session.loadingGraceTicks <= 0) {
                        RadioHud.stopBoombox();
                        session = null;
                    }
                } else if (session.paused) {
                    // Пока трек на паузе, не сбрасываем сессию.
                    session.activeGraceTicks = 20;
                } else if (--session.activeGraceTicks <= 0) {
                    DiscTrackData finished = session.data;
                    boolean shouldRepeat = repeat && inventoryHasBoomboxWithTrack(mc.player, finished);
                    RadioHud.stopBoombox();
                    session = null;
                    if (shouldRepeat) {
                        var cached = DiscCacheManager.clientCache().touchAndGet(finished.sha256());
                        if (cached.isPresent()) {
                            startNow(finished, cached.get());
                        }
                    }
                }
            } else {
                session.activeGraceTicks = 20;
                session.loadingGraceTicks = 1200;
                session.sound.setBoomboxVolume(volume);
                BoomboxAudioStream stream = session.sound.decoded();
                if (stream != null) stream.setPaused(session.paused);
                if (inventoryHasBoomboxWithTrack(mc.player, session.data)) {
                    session.inventoryGraceTicks = INVENTORY_GRACE_TICKS;
                } else if (--session.inventoryGraceTicks <= 0) {
                    stopActive();
                }
            }
        }

        if (dirty && ++idleSaveTicks >= 40) saveNow();
    }

    private static boolean inventoryHasBoomboxWithTrack(Player player, DiscTrackData data) {
        if (isBoomboxWithTrack(player.containerMenu.getCarried(), data)) return true;
        for (ItemStack stack : player.getInventory().items) {
            if (isBoomboxWithTrack(stack, data)) return true;
        }
        for (ItemStack stack : player.getInventory().offhand) {
            if (isBoomboxWithTrack(stack, data)) return true;
        }
        for (ItemStack stack : player.getInventory().armor) {
            if (isBoomboxWithTrack(stack, data)) return true;
        }
        for (Slot slot : player.containerMenu.slots) {
            if (isBoomboxWithTrack(slot.getItem(), data)) return true;
        }
        return false;
    }

    private static boolean isBoomboxWithTrack(ItemStack stack, DiscTrackData data) {
        if (stack.isEmpty() || !stack.is(CustomDiscsMod.BOOMBOX)) return false;
        DiscTrackData stored = stack.get(CustomDiscsMod.BOOMBOX_TRACK);
        return stored != null && stored.sha256().equals(data.sha256());
    }

    public static void handleDisconnect() {
        stopActive();
        saveNow();
    }
}
