package com.customdiscs.bukkit;

import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

final class DiscPlayback {
    static final int RATE = 44100;
    static final int BLOCK_BYTES = 516;
    static final int BLOCK_SAMPLES = 1024;
    static final int HEADER_BYTES = 12;

    private final CustomDiscsPlugin plugin;
    private final Map<UUID, Playback> active = new HashMap<>();
    private int nextId = -1;

    DiscPlayback(CustomDiscsPlugin plugin) {
        this.plugin = plugin;
    }

    void start(UUID device, Path file, Supplier<Location> position, int radius,
               Runnable onEnd, Runnable onClose) throws IOException {
        var audio = new RandomAccessFile(file.toFile(), "r");
        try {
            audio.seek(HEADER_BYTES);
        } catch (IOException ex) {
            audio.close();
            throw ex;
        }
        stop(device);
        active.put(device, new Playback(nextId--, audio, position, radius, onEnd, onClose));
    }

    void move(UUID previous, UUID current) {
        Playback playing = active.remove(previous);
        if (playing == null) return;
        stop(current);
        active.put(current, playing);
    }

    void togglePause(UUID device) {
        Playback playing = active.get(device);
        if (playing != null) playing.paused = !playing.paused;
    }

    boolean isPlaying(UUID device) {
        Playback playback = active.get(device);
        return playback != null && !playback.paused;
    }

    boolean isPaused(UUID device) {
        Playback playback = active.get(device);
        return playback != null && playback.paused;
    }

    int elapsed(UUID device) {
        Playback playback = active.get(device);
        return playback == null ? 0 : playback.elapsedTicks / 20;
    }

    void stop(UUID device) {
        Playback playback = active.remove(device);
        if (playback != null) close(playback);
    }

    void stopAll() {
        active.values().forEach(this::close);
        active.clear();
    }

    void tick() {
        var finished = new java.util.ArrayList<Runnable>();
        var iterator = active.values().iterator();
        while (iterator.hasNext()) {
            Playback playback = iterator.next();
            try {
                if (update(playback)) continue;
                if (playback.tailTicks >= 12) finished.add(playback.onEnd);
            } catch (IOException ex) {
                plugin.getLogger().warning("Could not read a recorded disc: " + ex.getMessage());
            }
            iterator.remove();
            close(playback);
        }
        finished.forEach(Runnable::run);
    }

    private boolean update(Playback playback) throws IOException {
        Location center = playback.position.get();
        if (center == null) return false;
        Set<Player> listeners = new HashSet<>();
        for (Player player : center.getWorld().getPlayers()) {
            if (!player.getListeningPluginChannels().containsAll(RadioRelay.OUTGOING)
                || player.getLocation().add(0, 1, 0).distanceSquared(center) > playback.radius * playback.radius) continue;
            listeners.add(player);
            if (!playback.listeners.contains(player)) {
                send(player, RadioRelay.START_OUT, RadioRelay.packet(out -> {
                    RadioRelay.writeVarInt(out, playback.id);
                    out.writeByte(playback.radius == 16 ? 0 : 1);
                    RadioRelay.writePosition(out, center);
                    RadioRelay.writeVarInt(out, RATE);
                    out.writeFloat(1);
                    out.writeBoolean(playback.paused);
                    for (String field : new String[]{"", "", "local", "", "Custom Discs"}) {
                        RadioRelay.writeString(out, field);
                    }
                    RadioRelay.writeVarInt(out, 0);
                    out.writeInt(0xE0E0E0);
                }));
            }
        }
        for (Player player : playback.listeners) {
            if (!listeners.contains(player)) sendStop(player, playback);
        }
        playback.listeners = listeners;
        if (playback.paused != playback.lastPaused || playback.ticks++ % 4 == 0) {
            playback.lastPaused = playback.paused;
            broadcast(playback, RadioRelay.UPDATE_OUT, RadioRelay.packet(out -> {
                RadioRelay.writeVarInt(out, playback.id);
                RadioRelay.writePosition(out, center);
                out.writeFloat(1);
                out.writeBoolean(playback.paused);
            }));
        }
        if (playback.paused) return true;
        playback.elapsedTicks++;
        long remaining = playback.audio.length() - playback.audio.getFilePointer();
        if (remaining == 0) return ++playback.tailTicks < 12;
        playback.samples += RATE / 20;
        int blocks = playback.samples / BLOCK_SAMPLES;
        playback.samples %= BLOCK_SAMPLES;
        byte[] chunk = new byte[(int) Math.min(remaining, blocks * BLOCK_BYTES)];
        playback.audio.readFully(chunk);
        broadcast(playback, RadioRelay.CHUNK_OUT, RadioRelay.packet(out -> {
            RadioRelay.writeVarInt(out, playback.id);
            RadioRelay.writeVarInt(out, playback.sequence++);
            RadioRelay.writeVarInt(out, chunk.length);
            out.write(chunk);
        }));
        return true;
    }

    private void close(Playback playback) {
        for (Player listener : playback.listeners) sendStop(listener, playback);
        try {
            playback.audio.close();
        } catch (IOException ignored) {
        } finally {
            playback.onClose.run();
        }
    }

    private void sendStop(Player listener, Playback playback) {
        send(listener, RadioRelay.STOP_OUT, RadioRelay.packet(out -> RadioRelay.writeVarInt(out, playback.id)));
    }

    private void broadcast(Playback playback, String channel, byte[] payload) {
        for (Player listener : playback.listeners) send(listener, channel, payload);
    }

    private void send(Player player, String channel, byte[] payload) {
        if (player.isOnline() && plugin.isEnabled() && player.getListeningPluginChannels().contains(channel)) {
            player.sendPluginMessage(plugin, channel, payload);
        }
    }

    private static final class Playback {
        final int id;
        final RandomAccessFile audio;
        final Supplier<Location> position;
        final int radius;
        Set<Player> listeners = Set.of();
        boolean paused;
        boolean lastPaused;
        int ticks;
        int samples;
        int sequence;
        int tailTicks;
        int elapsedTicks;
        final Runnable onEnd;
        final Runnable onClose;

        Playback(int id, RandomAccessFile audio, Supplier<Location> position, int radius, Runnable onEnd, Runnable onClose) {
            this.id = id;
            this.audio = audio;
            this.position = position;
            this.radius = radius;
            this.onEnd = onEnd;
            this.onClose = onClose;
        }
    }
}
