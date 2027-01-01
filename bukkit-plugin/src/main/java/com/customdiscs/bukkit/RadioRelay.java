package com.customdiscs.bukkit;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class RadioRelay implements PluginMessageListener, Listener {
    private static final String CAPABILITY = "customdiscs:bukkit_radio_v1";
    private static final String START_IN = "customdiscs:live_audio_start_c2s";
    private static final String CHUNK_IN = "customdiscs:live_audio_chunk_c2s";
    private static final String UPDATE_IN = "customdiscs:live_audio_update_c2s";
    private static final String STOP_IN = "customdiscs:live_audio_stop_c2s";
    static final String START_OUT = "customdiscs:live_audio_start_s2c";
    static final String CHUNK_OUT = "customdiscs:live_audio_chunk_s2c";
    static final String UPDATE_OUT = "customdiscs:live_audio_update_s2c";
    static final String STOP_OUT = "customdiscs:live_audio_stop_s2c";
    static final Set<String> OUTGOING = Set.of(START_OUT, CHUNK_OUT, UPDATE_OUT, STOP_OUT);
    private static final int CHUNK_BYTES = 2064;
    private static final int RADIUS_SQUARED = 16 * 16;
    private final CustomDiscsPlugin plugin;
    private final Map<UUID, Stream> streams = new HashMap<>();
    private final Map<UUID, Long> lastStart = new HashMap<>();
    private int nextRelayId = 1;
    private long tick;

    RadioRelay(CustomDiscsPlugin plugin) {
        this.plugin = plugin;
    }

    void register() {
        var messenger = plugin.getServer().getMessenger();
        for (String channel : Set.of(CAPABILITY, START_IN, CHUNK_IN, UPDATE_IN, STOP_IN)) {
            messenger.registerIncomingPluginChannel(plugin, channel, this);
        }
        for (String channel : OUTGOING) messenger.registerOutgoingPluginChannel(plugin, channel);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] bytes) {
        if (channel.equals(CAPABILITY) || bytes.length > 4096 || !player.isOp()) return;
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            int clientId = readVarInt(in);
            if (channel.equals(START_IN)) {
                start(player, clientId, in);
                return;
            }
            Stream stream = streams.get(player.getUniqueId());
            if (stream == null || stream.clientId != clientId) return;
            switch (channel) {
                case CHUNK_IN -> chunk(stream, in);
                case UPDATE_IN -> {
                    in.skipNBytes(25);
                    float volume = in.readFloat();
                    boolean paused = in.readBoolean();
                    if (!Float.isFinite(volume) || in.available() != 0) return;
                    if (stream.paused && !paused) stream.lastChunk = tick;
                    stream.volume = Math.clamp(volume, 0f, 1f);
                    stream.paused = paused;
                }
                case STOP_IN -> {
                    if (in.available() == 0) stop(player.getUniqueId());
                }
                default -> { }
            }
        } catch (IOException ignored) {
            // Drop truncated or malformed packets.
        }
    }

    private void start(Player player, int clientId, DataInputStream in) throws IOException {
        UUID owner = player.getUniqueId();
        if (tick < lastStart.getOrDefault(owner, -20L) + 20 || in.readUnsignedByte() != 0) return;
        in.skipNBytes(33); // Position fields are supplied by the server, not the sender.
        int sampleRate = readVarInt(in);
        float volume = in.readFloat();
        if (sampleRate < 8000 || sampleRate > 96000 || !Float.isFinite(volume)) return;
        lastStart.put(owner, tick);
        stop(owner);
        Stream stream = new Stream(player, clientId, nextRelayId++, sampleRate, Math.clamp(volume, 0f, 1f), tick);
        streams.put(owner, stream);
        refresh(stream);
    }

    private void chunk(Stream stream, DataInputStream in) throws IOException {
        int sequence = readVarInt(in);
        int size = readVarInt(in);
        if (stream.paused || stream.tokens == 0 || sequence <= stream.lastSequence
            || size != CHUNK_BYTES || in.available() != size) return;
        byte[] audio = in.readNBytes(size);
        stream.tokens--;
        stream.lastSequence = sequence;
        stream.lastChunk = tick;
        broadcast(stream, CHUNK_OUT, packet(out -> {
            writeVarInt(out, stream.relayId);
            writeVarInt(out, sequence);
            writeVarInt(out, size);
            out.write(audio);
        }));
    }

    private void tick() {
        tick++;
        for (Stream stream : new ArrayList<>(streams.values())) {
            if (stream.owner.getWorld() != stream.world || !stream.owner.isOp()
                || (!stream.paused && tick - stream.lastChunk > 200)) {
                stop(stream.owner.getUniqueId());
                continue;
            }
            stream.tokens = Math.min(16, stream.tokens + 2);
            if (tick % 4 == 0) refresh(stream);
        }
    }

    private void refresh(Stream stream) {
        Location center = stream.owner.getLocation().add(0, 1, 0);
        Set<Player> nearby = new HashSet<>();
        for (Player listener : center.getWorld().getPlayers()) {
            if (listener == stream.owner || !listener.getListeningPluginChannels().containsAll(OUTGOING)
                || listener.getLocation().add(0, 1, 0).distanceSquared(center) > RADIUS_SQUARED) continue;
            nearby.add(listener);
            if (!stream.listeners.contains(listener)) {
                listener.sendPluginMessage(plugin, START_OUT, packet(out -> {
                    writeVarInt(out, stream.relayId);
                    out.writeByte(0);
                    writePosition(out, center);
                    writeVarInt(out, stream.sampleRate);
                    out.writeFloat(stream.volume);
                    out.writeBoolean(stream.paused);
                    writeString(out, "");
                    writeString(out, "");
                    writeString(out, "local");
                    writeString(out, stream.owner.getName());
                    writeString(out, "Custom Discs Radio");
                    writeVarInt(out, 0);
                    out.writeInt(0xE0E0E0);
                }));
            }
        }
        for (Player listener : stream.listeners) {
            if (!nearby.contains(listener)) sendStop(listener, stream);
        }
        stream.listeners = nearby;
        broadcast(stream, UPDATE_OUT, packet(out -> {
            writeVarInt(out, stream.relayId);
            writePosition(out, center);
            out.writeFloat(stream.volume);
            out.writeBoolean(stream.paused);
        }));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        stop(playerId);
        lastStart.remove(playerId);
        for (Stream stream : streams.values()) stream.listeners.remove(event.getPlayer());
    }

    private void stop(UUID owner) {
        Stream stream = streams.remove(owner);
        if (stream != null) {
            for (Player listener : stream.listeners) sendStop(listener, stream);
        }
    }

    private void sendStop(Player listener, Stream stream) {
        if (listener.isOnline() && listener.getListeningPluginChannels().contains(STOP_OUT)) {
            listener.sendPluginMessage(plugin, STOP_OUT, packet(out -> writeVarInt(out, stream.relayId)));
        }
    }

    private void broadcast(Stream stream, String channel, byte[] bytes) {
        for (Player listener : stream.listeners) {
            if (listener.isOnline() && listener.getWorld() == stream.world
                && listener.getListeningPluginChannels().contains(channel)) {
                listener.sendPluginMessage(plugin, channel, bytes);
            }
        }
    }

    static void writePosition(DataOutputStream out, Location position) throws IOException {
        out.writeDouble(position.getX());
        out.writeDouble(position.getY());
        out.writeDouble(position.getZ());
    }

    private static int readVarInt(DataInputStream in) throws IOException {
        int result = 0;
        for (int shift = 0; shift < 32; shift += 7) {
            int value = in.readUnsignedByte();
            if (shift == 28 && (value & 0xF0) != 0) throw new IOException("Invalid VarInt");
            result |= (value & 0x7F) << shift;
            if ((value & 0x80) == 0) return result;
        }
        throw new IOException("Invalid VarInt");
    }

    static void writeVarInt(DataOutputStream out, int value) throws IOException {
        while ((value & ~0x7F) != 0) {
            out.writeByte((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    static void writeString(DataOutputStream out, String value) throws IOException {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, encoded.length);
        out.write(encoded);
    }

    static byte[] packet(PacketWriter writer) {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            writer.write(out);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        return bytes.toByteArray();
    }

    @FunctionalInterface
    interface PacketWriter {
        void write(DataOutputStream out) throws IOException;
    }

    private static final class Stream {
        final Player owner;
        final org.bukkit.World world;
        final int clientId;
        final int relayId;
        final int sampleRate;
        Set<Player> listeners = new HashSet<>();
        long lastChunk;
        int lastSequence = -1;
        int tokens = 16;
        float volume;
        boolean paused;

        Stream(Player owner, int clientId, int relayId, int sampleRate, float volume, long tick) {
            this.owner = owner;
            this.world = owner.getWorld();
            this.clientId = clientId;
            this.relayId = relayId;
            this.sampleRate = sampleRate;
            this.volume = volume;
            this.lastChunk = tick;
        }
    }
}
