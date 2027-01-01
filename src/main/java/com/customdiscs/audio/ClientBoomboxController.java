package com.customdiscs.audio;

import com.customdiscs.block.BoomboxBlockEntity;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.network.DiscNetworking;
import com.customdiscs.ui.RadioHud;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Клиентский проигрыватель бумбокса: проигрывает одиночные и многотрековые
 * пластинки из инвентаря и продолжает играть как 3D-источник звука, если
 * бумбокс выброшен на землю.
 */
public final class ClientBoomboxController {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private static final java.util.Random RANDOM = new java.util.Random();
    private static final long REVISION_STEP = 1L;
    private static final int INVENTORY_GRACE_TICKS = 40;
    private static final double WORLD_SEARCH_RADIUS = 64.0;

    private static boolean initialized;
    private static long revision;
    private static EqualizerState equalizer = EqualizerState.defaults();
    private static float volume = BoomboxSettings.DEFAULT_VOLUME;
    private static boolean repeat;
    private static boolean shuffle;
    private static boolean dirty;
    private static int idleSaveTicks;

    private static Session session;
    private static Pending pending;

    private ClientBoomboxController() {}

    private static final class Session {
        final DiscTrackData data;
        final BoomboxSoundInstance sound;
        final List<DiscTrackData> playlist;
        final int currentIndex;
        String boomboxId;
        final boolean bukkit;
        Vec3 bukkitWorldPos;
        int bukkitStreamId;
        boolean paused;
        int inventoryGraceTicks = INVENTORY_GRACE_TICKS;
        int activeGraceTicks = 20;
        int loadingGraceTicks = 1200;
        BoomboxLocation lastWorldLoc = BoomboxLocation.MISSING;
        int worldScanCooldown = 0;

        Session(DiscTrackData data, BoomboxSoundInstance sound,
                List<DiscTrackData> playlist, int currentIndex, String boomboxId) {
            this(data, sound, playlist, currentIndex, boomboxId, false, null);
        }

        Session(DiscTrackData data, BoomboxSoundInstance sound,
                List<DiscTrackData> playlist, int currentIndex, String boomboxId,
                boolean bukkit, Vec3 bukkitWorldPos) {
            this.data = data;
            this.sound = sound;
            this.playlist = playlist;
            this.currentIndex = currentIndex;
            this.boomboxId = boomboxId == null ? "" : boomboxId;
            this.bukkit = bukkit;
            this.bukkitWorldPos = bukkitWorldPos;
        }
    }

    private record Pending(DiscTrackData data, List<DiscTrackData> playlist, int currentIndex, String boomboxId) {}

    private record BoomboxLocation(boolean found, boolean world, double x, double y, double z, String foundId) {
        static final BoomboxLocation MISSING = new BoomboxLocation(false, false, 0, 0, 0, "");
        static BoomboxLocation personal(String id) { return new BoomboxLocation(true, false, 0, 0, 0, id); }
        static BoomboxLocation at(double x, double y, double z, String id) {
            return new BoomboxLocation(true, true, x, y, z, id);
        }
    }

    public static void initialize() {
        if (initialized) return;
        initialized = true;
        BoomboxSettings.Snapshot snapshot = BoomboxSettings.load(settingsPath());
        revision = snapshot.equalizer().revision();
        equalizer = snapshot.equalizer();
        volume = snapshot.volume();
        repeat = snapshot.repeat();
        shuffle = snapshot.shuffle();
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

    public static boolean shuffle() {
        initialize();
        return shuffle;
    }

    public static void setShuffle(boolean value) {
        initialize();
        if (shuffle == value) return;
        shuffle = value;
        markDirty();
    }

    public static void toggleShuffle() {
        setShuffle(!shuffle());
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
        Session s = session;
        BoomboxSoundInstance sound = s == null ? null : s.sound;
        if (sound != null) {
            sound.setBoomboxVolume(volume);
            LiveAudioClientManager.updateActiveTransmit(
                sound.isWorldPositioned(), sound.targetX(), sound.targetY(), sound.targetZ(),
                volume, s.paused
            );
        }
        markDirty();
    }

    private static void markDirty() {
        dirty = true;
        idleSaveTicks = 0;
    }

    public static void saveNow() {
        if (!initialized || !dirty) return;
        try {
            BoomboxSettings.save(settingsPath(), equalizer, volume, repeat, shuffle);
            dirty = false;
            idleSaveTicks = 0;
        } catch (IOException ex) {
            LOGGER.warn("Не удалось сохранить настройки бумбокса в {}", settingsPath(), ex);
        }
    }

    public static boolean hasPending() {
        return pending != null;
    }

    public static DiscTrackData currentTrack() {
        if (session != null) return session.data;
        if (pending != null) return pending.data();
        return null;
    }

    public static int currentIndex() {
        if (session != null) return session.currentIndex;
        if (pending != null) return pending.currentIndex();
        return 0;
    }

    public static int playlistSize() {
        if (session != null) return session.playlist.size();
        if (pending != null) return pending.playlist().size();
        return 0;
    }

    public static boolean isCurrent(DiscTrackData data) {
        if (data == null) return false;
        if (session != null && session.data.sha256().equals(data.sha256())) return true;
        return pending != null && pending.data().sha256().equals(data.sha256());
    }

    public static boolean isCurrentDisc(List<DiscTrackData> tracks) {
        if (tracks == null || tracks.isEmpty()) return false;
        if (session != null && samePlaylist(session.playlist, tracks)) return true;
        return pending != null && samePlaylist(pending.playlist(), tracks);
    }

    public static boolean isPlaying(DiscTrackData data) {
        return session != null && !session.paused && data != null
            && session.data.sha256().equals(data.sha256());
    }

    public static boolean isPlayingDisc(List<DiscTrackData> tracks) {
        return session != null && !session.paused && tracks != null && !tracks.isEmpty()
            && samePlaylist(session.playlist, tracks);
    }

    public static boolean isPaused(DiscTrackData data) {
        return session != null && session.paused && data != null
            && session.data.sha256().equals(data.sha256());
    }

    public static boolean isPausedDisc(List<DiscTrackData> tracks) {
        return session != null && session.paused && tracks != null && !tracks.isEmpty()
            && samePlaylist(session.playlist, tracks);
    }

    public static void togglePlayback(DiscTrackData data) {
        if (data == null) return;
        togglePlayback(List.of(data), "");
    }

    public static void togglePlayback(List<DiscTrackData> tracks, String boomboxId) {
        initialize();
        if (tracks == null || tracks.isEmpty()) return;
        List<DiscTrackData> normalized = List.copyOf(tracks);
        if (session != null && samePlaylist(session.playlist, normalized)
            && (boomboxId == null || boomboxId.isEmpty() || boomboxId.equals(session.boomboxId))) {
            togglePause();
            return;
        }
        startIndex(normalized, 0, boomboxId == null ? "" : boomboxId, null);
    }

    public static void toggleActivePlayback(String boomboxId) {
        if (session != null && !boomboxId.isEmpty() && boomboxId.equals(session.boomboxId)) {
            togglePause();
        }
    }

    private static void togglePause() {
        session.paused = !session.paused;
        BoomboxSoundInstance sound = session.sound;
        sound.setPaused(session.paused);
        LiveAudioClientManager.updateActiveTransmit(
            sound.isWorldPositioned(), sound.targetX(), sound.targetY(), sound.targetZ(), volume, session.paused
        );
    }

    public static void playNext() {
        initialize();
        List<DiscTrackData> pl = session != null ? session.playlist : pending != null ? pending.playlist() : null;
        if (pl == null || pl.size() <= 1) return;
        int cur = session != null ? session.currentIndex : pending.currentIndex();
        String id = session != null ? session.boomboxId : pending.boomboxId();
        int next;
        if (shuffle && pl.size() > 1) {
            next = RANDOM.nextInt(pl.size());
            if (next == cur) next = (next + 1) % pl.size();
        } else {
            next = (cur + 1) % pl.size();
        }
        startIndex(pl, next, id, null);
    }

    public static void playPrev() {
        initialize();
        List<DiscTrackData> pl = session != null ? session.playlist : pending != null ? pending.playlist() : null;
        if (pl == null || pl.size() <= 1) return;
        int cur = session != null ? session.currentIndex : pending.currentIndex();
        String id = session != null ? session.boomboxId : pending.boomboxId();
        int prev = (cur - 1 + pl.size()) % pl.size();
        startIndex(pl, prev, id, null);
    }

    private static void startIndex(List<DiscTrackData> playlist, int index, String boomboxId, BoomboxLocation loc) {
        if (playlist == null || playlist.isEmpty()) return;
        int safeIdx = Math.max(0, Math.min(playlist.size() - 1, index));
        DiscTrackData data = playlist.get(safeIdx);
        stopActive();
        var cached = DiscCacheManager.clientCache().touchAndGet(data.sha256());
        if (cached.isPresent()) {
            startNow(data, cached.get(), playlist, safeIdx, boomboxId, loc);
        } else {
            pending = new Pending(data, playlist, safeIdx, boomboxId == null ? "" : boomboxId);
            ClientPlayNetworking.send(new DiscNetworking.RequestAudioC2S(data.sha256()));
        }
    }

    /** Вызывается из общего клиентского обработчика DownloadChunkS2C. */
    public static void onFileDownloaded(String sha256) {
        if (pending == null || !pending.data().sha256().equals(sha256)) return;
        Pending p = pending;
        pending = null;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        BoomboxLocation loc = findBoomboxLocation(mc, mc.player, p.boomboxId(), p.playlist());
        DiscCacheManager.clientCache().touchAndGet(sha256)
            .ifPresent(path -> startNow(p.data(), path, p.playlist(), p.currentIndex(), p.boomboxId(), loc));
    }

    private static void startNow(DiscTrackData data, Path path,
                                 List<DiscTrackData> playlist, int index,
                                 String boomboxId, BoomboxLocation initialLoc) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        BoomboxLocation loc = initialLoc != null ? initialLoc
            : findBoomboxLocation(mc, mc.player, boomboxId, playlist);
        boolean dropped = loc.found() && loc.world();
        double sx = dropped ? loc.x() : mc.player.getX();
        double sy = dropped ? loc.y() : (mc.player.getY() + 1.0);
        double sz = dropped ? loc.z() : mc.player.getZ();
        LiveAudioTransmitter tx = LiveAudioClientManager.beginBoomboxTransmit(
            data, dropped, sx, sy, sz, volume
        );
        BoomboxSoundInstance sound = new BoomboxSoundInstance(
            path, 0L, ClientBoomboxController::equalizer, 0.0, 0.0, 0.0, tx
        );
        if (dropped) {
            sound.setWorldPosition(loc.x(), loc.y(), loc.z());
        } else {
            sound.setPersonal();
        }
        sound.setBoomboxVolume(volume);
        String resolvedId = (boomboxId != null && !boomboxId.isEmpty()) ? boomboxId : loc.foundId();
        session = new Session(data, sound, playlist, index, resolvedId);
        mc.getSoundManager().play(sound);
        RadioHud.startBoombox(data, sound, 0L);
    }

    public static void startOnlineStream(DiscTrackData data, StreamingAudioStream stream, String boomboxId) {
        startOnlineStream(data, stream, boomboxId, false, null);
    }

    public static void startOnlineStream(DiscTrackData data, StreamingAudioStream stream, String boomboxId,
                                         boolean bukkit, Vec3 bukkitWorldPos) {
        initialize();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || data == null || stream == null) return;
        stopActive();
        BoomboxLocation loc;
        if (bukkit && bukkitWorldPos != null) {
            loc = BoomboxLocation.at(bukkitWorldPos.x, bukkitWorldPos.y, bukkitWorldPos.z, boomboxId == null ? "" : boomboxId);
        } else {
            loc = findBoomboxLocation(mc, mc.player, boomboxId, List.of(data));
        }
        boolean dropped = loc.found() && loc.world();
        double sx = dropped ? loc.x() : mc.player.getX();
        double sy = dropped ? loc.y() : (mc.player.getY() + 1.0);
        double sz = dropped ? loc.z() : mc.player.getZ();
        LiveAudioTransmitter tx = LiveAudioClientManager.beginBoomboxTransmit(
            data, dropped, sx, sy, sz, volume
        );
        BoomboxSoundInstance sound = new BoomboxSoundInstance(
            () -> stream, ClientBoomboxController::equalizer, tx
        );
        if (dropped) {
            sound.setWorldPosition(loc.x(), loc.y(), loc.z());
        } else {
            sound.setPersonal();
        }
        sound.setBoomboxVolume(volume);
        String resolvedId = (boomboxId != null && !boomboxId.isEmpty()) ? boomboxId : loc.foundId();
        session = new Session(data, sound, List.of(data), 0, resolvedId, bukkit, bukkitWorldPos);
        if (bukkit && tx.bindBukkitBoombox(resolvedId)) session.bukkitStreamId = tx.streamId();
        mc.getSoundManager().play(sound);
        RadioHud.startBoombox(data, sound, 0L);
    }

    static void applyBukkitSource(int streamId, int mode, Vec3 pos) {
        if (session == null || session.bukkitStreamId != streamId) return;
        if (mode == 0) stopActive();
        else session.bukkitWorldPos = pos;
    }

    public static void stopActive() {
        pending = null;
        RadioHud.stopBoombox();
        if (session != null) {
            BoomboxSoundInstance sound = session.sound;
            session = null;
            sound.markStopped();
            LiveAudioClientManager.stopTransmit();
            Minecraft.getInstance().getSoundManager().stop(sound);
        }
    }

    public static void onDiscChanged(DiscTrackData data) {
        if (data == null) {
            onDiscChanged(List.of());
        } else {
            onDiscChanged(List.of(data));
        }
    }

    /**
     * При смене/извлечении пластинки в открытом GUI останавливает несовпавшую
     * пластинку. Закрытие GUI при этом НЕ останавливает музыку.
     */
    public static void onDiscChanged(List<DiscTrackData> tracks) {
        boolean empty = tracks == null || tracks.isEmpty();
        if (session != null && (empty || !samePlaylist(session.playlist, tracks))) {
            stopActive();
        } else if (pending != null && (empty || !samePlaylist(pending.playlist(), tracks))) {
            pending = null;
        }
    }

    public static void tick() {
        long tickStart = PerfMonitor.start();
        initialize();
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            if (session != null || pending != null) stopActive();
            return;
        }

        if (session != null) {
            BoomboxLocation loc;
            if (session.bukkitStreamId != 0) {
                Vec3 pos = session.bukkitWorldPos;
                loc = pos == null ? BoomboxLocation.personal(session.boomboxId)
                    : BoomboxLocation.at(pos.x, pos.y, pos.z, session.boomboxId);
            } else if (session.bukkit && session.bukkitWorldPos != null) {
                double distSq = mc.player.distanceToSqr(session.bukkitWorldPos);
                loc = distSq <= WORLD_SEARCH_RADIUS * WORLD_SEARCH_RADIUS
                    ? BoomboxLocation.at(session.bukkitWorldPos.x, session.bukkitWorldPos.y, session.bukkitWorldPos.z, session.boomboxId)
                    : BoomboxLocation.MISSING;
            } else {
                ItemStack invMatch = findInInventory(mc.player, session.boomboxId, session.playlist);
                if (!invMatch.isEmpty()) {
                    loc = BoomboxLocation.personal(extractBoomboxId(invMatch));
                    session.lastWorldLoc = BoomboxLocation.MISSING;
                    session.worldScanCooldown = 0;
                } else if (session.lastWorldLoc.found() && session.lastWorldLoc.world() && session.worldScanCooldown > 0) {
                    session.worldScanCooldown--;
                    BoomboxLocation cached = session.lastWorldLoc;
                    double dx = cached.x() - mc.player.getX();
                    double dy = cached.y() - mc.player.getY();
                    double dz = cached.z() - mc.player.getZ();
                    boolean inRange = (dx * dx + dy * dy + dz * dz) <= WORLD_SEARCH_RADIUS * WORLD_SEARCH_RADIUS;
                    if (inRange) {
                        loc = cached;
                    } else {
                        loc = findBoomboxLocation(mc, mc.player, session.boomboxId, session.playlist);
                        session.lastWorldLoc = loc.world() ? loc : BoomboxLocation.MISSING;
                        session.worldScanCooldown = 10;
                    }
                } else if (session.worldScanCooldown <= 0) {
                    loc = findBoomboxLocation(mc, mc.player, session.boomboxId, session.playlist);
                    session.lastWorldLoc = loc.world() ? loc : BoomboxLocation.MISSING;
                    session.worldScanCooldown = 10;
                } else {
                    session.worldScanCooldown--;
                    loc = BoomboxLocation.MISSING;
                }
                if (!loc.found() && session.bukkit && mc.screen instanceof com.customdiscs.ui.BoomboxScreen) {
                    loc = BoomboxLocation.personal(session.boomboxId);
                }
            }
            if (loc.found() && session.boomboxId.isEmpty() && !loc.foundId().isEmpty()) {
                session.boomboxId = loc.foundId();
            }

            if (!mc.getSoundManager().isActive(session.sound)) {
                if (session.sound.decoded() == null) {
                    // VKRA декодируется целиком в фоне; ждём поток до 60 секунд.
                    if (--session.loadingGraceTicks <= 0) {
                        RadioHud.stopBoombox();
                        session = null;
                    }
                } else if (session.paused) {
                    session.activeGraceTicks = 20;
                } else if (--session.activeGraceTicks <= 0) {
                    List<DiscTrackData> pl = session.playlist;
                    int prevIdx = session.currentIndex;
                    int nextIdx = prevIdx + 1;
                    String id = session.boomboxId;
                    boolean wasOnline = !pl.isEmpty() && pl.get(0).sha256().startsWith("stream:");
                    boolean wasBukkit = session.bukkit;
                    Vec3 wasBukkitPos = session.bukkitWorldPos;
                    RadioHud.stopBoombox();
                    session = null;

                    if (loc.found()) {
                        if (wasOnline) {
                            com.customdiscs.ui.BoomboxScreen.onOnlineTrackFinished(id, wasBukkit, wasBukkitPos);
                        } else if (shuffle && pl.size() > 1) {
                            int rnd = RANDOM.nextInt(pl.size());
                            if (rnd == prevIdx) rnd = (rnd + 1) % pl.size();
                            startIndex(pl, rnd, id, loc);
                        } else if (pl.size() > 1 && nextIdx < pl.size()) {
                            startIndex(pl, nextIdx, id, loc);
                        } else if (repeat) {
                            startIndex(pl, 0, id, loc);
                        }
                    }
                }
            } else {
                session.activeGraceTicks = 20;
                session.loadingGraceTicks = 1200;
                session.sound.setBoomboxVolume(volume);
                BoomboxAudioStream stream = session.sound.decoded();
                if (stream != null) stream.setPaused(session.paused);

                if (loc.found()) {
                    session.inventoryGraceTicks = INVENTORY_GRACE_TICKS;
                    if (loc.world()) {
                        session.sound.setWorldPosition(loc.x(), loc.y(), loc.z());
                        if (stream != null) stream.setSpatial(true, loc.x(), loc.y(), loc.z());
                        LiveAudioClientManager.updateActiveTransmit(true, loc.x(), loc.y(), loc.z(), volume, session.paused);
                    } else {
                        session.sound.setPersonal();
                        if (stream != null) stream.setSpatial(false, 0.0, 0.0, 0.0);
                        LiveAudioClientManager.updateActiveTransmit(false, mc.player.getX(), mc.player.getY() + 1.0, mc.player.getZ(), volume, session.paused);
                    }
                } else if (--session.inventoryGraceTicks <= 0) {
                    stopActive();
                }
            }
        }

        if (dirty && ++idleSaveTicks >= 40) saveNow();
        com.customdiscs.ui.RecordPlayerScreen.tickStation();
        PerfMonitor.check("boombox-tick", tickStart, 5.0, "");
    }

    private static BoomboxLocation findBoomboxLocation(
        Minecraft mc, Player player, String boomboxId, List<DiscTrackData> playlist
    ) {
        ItemStack match = findInInventory(player, boomboxId, playlist);
        if (!match.isEmpty()) {
            return BoomboxLocation.personal(extractBoomboxId(match));
        }
        if (mc.level != null) {
            BoomboxLocation placed = findPlacedBoombox(mc.level, player, boomboxId);
            if (placed.found()) return placed;
            List<ItemEntity> dropped = mc.level.getEntitiesOfClass(
                ItemEntity.class,
                player.getBoundingBox().inflate(WORLD_SEARCH_RADIUS),
                e -> !e.isRemoved() && isMatchingBoombox(e.getItem(), boomboxId, playlist)
            );
            ItemEntity best = null;
            double bestDistSq = Double.MAX_VALUE;
            for (ItemEntity entity : dropped) {
                double d = entity.distanceToSqr(player);
                if (d < bestDistSq) {
                    bestDistSq = d;
                    best = entity;
                }
            }
            if (best != null) {
                return BoomboxLocation.at(best.getX(), best.getY() + 0.25, best.getZ(), extractBoomboxId(best.getItem()));
            }
        }
        return BoomboxLocation.MISSING;
    }

    private static BoomboxLocation findPlacedBoombox(ClientLevel level, Player player, String boomboxId) {
        if (boomboxId == null || boomboxId.isEmpty()) return BoomboxLocation.MISSING;
        int minX = SectionPos.posToSectionCoord(player.getX() - WORLD_SEARCH_RADIUS);
        int maxX = SectionPos.posToSectionCoord(player.getX() + WORLD_SEARCH_RADIUS);
        int minZ = SectionPos.posToSectionCoord(player.getZ() - WORLD_SEARCH_RADIUS);
        int maxZ = SectionPos.posToSectionCoord(player.getZ() + WORLD_SEARCH_RADIUS);
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                LevelChunk chunk = level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
                if (chunk == null) continue;
                for (var entry : chunk.getBlockEntities().entrySet()) {
                    if (entry.getValue() instanceof BoomboxBlockEntity boombox
                        && !boombox.isRemoved() && boomboxId.equals(boombox.boomboxId())) {
                        Vec3 position = Vec3.atBottomCenterOf(entry.getKey()).add(0, .35, 0);
                        if (player.distanceToSqr(position) <= WORLD_SEARCH_RADIUS * WORLD_SEARCH_RADIUS) {
                            return BoomboxLocation.at(position.x, position.y, position.z, boomboxId);
                        }
                    }
                }
            }
        }
        return BoomboxLocation.MISSING;
    }

    private static ItemStack findInInventory(Player player, String boomboxId, List<DiscTrackData> playlist) {
        if (isMatchingBoombox(player.containerMenu.getCarried(), boomboxId, playlist)) {
            return player.containerMenu.getCarried();
        }
        for (ItemStack stack : player.getInventory().items) {
            if (isMatchingBoombox(stack, boomboxId, playlist)) return stack;
        }
        for (ItemStack stack : player.getInventory().offhand) {
            if (isMatchingBoombox(stack, boomboxId, playlist)) return stack;
        }
        for (ItemStack stack : player.getInventory().armor) {
            if (isMatchingBoombox(stack, boomboxId, playlist)) return stack;
        }
        for (Slot slot : player.containerMenu.slots) {
            if (isMatchingBoombox(slot.getItem(), boomboxId, playlist)) return slot.getItem();
        }
        return ItemStack.EMPTY;
    }

    private static String extractBoomboxId(ItemStack stack) {
        String id = stack.get(CustomDiscsMod.BOOMBOX_ID);
        if (id != null && !id.isEmpty()) return id;
        return com.customdiscs.item.BukkitCreativeItems.tags(stack).getString("customdiscs:device");
    }

    private static boolean hasBoomboxAntenna(ItemStack stack) {
        if (Boolean.TRUE.equals(stack.get(CustomDiscsMod.HAS_ANTENNA))) return true;
        return com.customdiscs.item.BukkitCreativeItems.tags(stack).getByte("customdiscs:antenna") != 0;
    }

    private static boolean isMatchingBoombox(ItemStack stack, String boomboxId, List<DiscTrackData> playlist) {
        if (stack.isEmpty() || !com.customdiscs.item.BukkitCreativeItems.isBoombox(stack)) return false;
        // Онлайн-стриминг на бумбоксе требует наличия вставленной антенны
        if (!playlist.isEmpty() && playlist.get(0).sha256().startsWith("stream:")) {
            if (!hasBoomboxAntenna(stack)) return false;
            String storedId = extractBoomboxId(stack);
            if (boomboxId != null && !boomboxId.isEmpty() && !storedId.isEmpty()) {
                return boomboxId.equals(storedId);
            }
            return true;
        }
        String storedId = extractBoomboxId(stack);
        if (boomboxId != null && !boomboxId.isEmpty() && !storedId.isEmpty()) {
            return boomboxId.equals(storedId);
        }
        List<DiscTrackData> storedPlaylist = stack.get(CustomDiscsMod.BOOMBOX_PLAYLIST);
        if (storedPlaylist != null && !storedPlaylist.isEmpty() && samePlaylist(storedPlaylist, playlist)) {
            return true;
        }
        DiscTrackData stored = stack.get(CustomDiscsMod.BOOMBOX_TRACK);
        return stored != null && !playlist.isEmpty() && stored.sha256().equals(playlist.get(0).sha256());
    }

    private static boolean samePlaylist(List<DiscTrackData> a, List<DiscTrackData> b) {
        if (a == b) return true;
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).sha256().equals(b.get(i).sha256())) return false;
        }
        return true;
    }

    public static void handleDisconnect() {
        OnlineStreamEngine.cancelAll();
        com.customdiscs.ui.RecordPlayerScreen.stopStationStream();
        stopActive();
        saveNow();
    }
}
