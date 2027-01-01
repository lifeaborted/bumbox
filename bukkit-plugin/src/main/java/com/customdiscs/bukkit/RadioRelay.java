package com.customdiscs.bukkit;

import org.bukkit.Location;
import org.bukkit.World;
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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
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
    private static final String BIND_IN = "customdiscs:bukkit_boombox_bind";
    private static final String SOURCE_OUT = "customdiscs:bukkit_boombox_source";
    private static final String QUEUE_IN = "customdiscs:bukkit_station_queue";
    private static final String PAUSE_OUT = "customdiscs:bukkit_station_pause";
    static final String START_OUT = "customdiscs:live_audio_start_s2c";
    static final String CHUNK_OUT = "customdiscs:live_audio_chunk_s2c";
    static final String UPDATE_OUT = "customdiscs:live_audio_update_s2c";
    static final String STOP_OUT = "customdiscs:live_audio_stop_s2c";
    static final Set<String> OUTGOING = Set.of(START_OUT, CHUNK_OUT, UPDATE_OUT, STOP_OUT);

    private static final byte SOURCE_BOOMBOX = 0;
    private static final byte SOURCE_STATION = 1;
    private static final int BLOCK_BYTES = 516;
    private static final int MAX_CHUNK_BYTES = 4096;
    private static final int BOOMBOX_RADIUS = 16;
    private static final int STATION_RADIUS = 64;
    private static final double MAX_DROP_DIST_SQ = 96.0 * 96.0;
    private static final int RING_SIZE = 2;

    interface DeviceAccess {
        boolean hasAntennaBoombox(Player player);
        BoomboxBinding bindBoombox(Player player, UUID id, Location placed);
        Location stationAudioCenter(World world, int x, int y, int z, Player requester);
    }

    interface BoomboxBinding {
        Location relayPosition();
        boolean personal(Player owner);
        void close();
    }

    private record PendingBinding(int clientId, UUID id, long tick) {}

    private final Map<UUID, PendingBinding> pendingBindings = new HashMap<>();
    private final CustomDiscsPlugin plugin;
    private DeviceAccess deviceAccess;
    private final Map<UUID, Stream> streams = new HashMap<>();
    private final Map<UUID, Long> lastStart = new HashMap<>();
    private int nextRelayId = 1;
    private long tick;

    RadioRelay(CustomDiscsPlugin plugin) {
        this.plugin = plugin;
    }

    void setDeviceAccess(DeviceAccess deviceAccess) {
        this.deviceAccess = deviceAccess;
    }

    void register() {
        var messenger = plugin.getServer().getMessenger();
        for (String channel : Set.of(CAPABILITY, START_IN, CHUNK_IN, UPDATE_IN, STOP_IN, QUEUE_IN, BIND_IN)) {
            messenger.registerIncomingPluginChannel(plugin, channel, this);
        }
        messenger.registerOutgoingPluginChannel(plugin, PAUSE_OUT);
        messenger.registerOutgoingPluginChannel(plugin, SOURCE_OUT);
        for (String channel : OUTGOING) messenger.registerOutgoingPluginChannel(plugin, channel);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 1, 1);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] bytes) {
        if (channel.equals(CAPABILITY) || bytes.length > 4096) return;
        try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
            int clientId = readVarInt(in);
            if (channel.equals(BIND_IN)) {
                if (in.available() == 16) {
                    pendingBindings.put(player.getUniqueId(), new PendingBinding(clientId, new UUID(in.readLong(), in.readLong()), tick));
                }
                return;
            }
            if (channel.equals(START_IN)) {
                start(player, clientId, in);
                return;
            }
            Stream stream = streams.get(player.getUniqueId());
            if (stream == null || stream.clientId != clientId) return;
            switch (channel) {
                case QUEUE_IN -> readStationQueue(stream, in);
                case CHUNK_IN -> chunk(stream, in);
                case UPDATE_IN -> update(player, stream, in);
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
        PendingBinding pending = pendingBindings.remove(owner);
        if (tick < lastStart.getOrDefault(owner, -10L) + 10) {
            if (pending != null && pending.clientId() == clientId) sendBoomboxSource(player, clientId, null, false);
            return;
        }

        int sourceType = in.readUnsignedByte();
        if (sourceType != SOURCE_BOOMBOX && sourceType != SOURCE_STATION) return;

        long packedPos = in.readLong();
        int bx = (int) (packedPos >> 38);
        int bz = (int) ((packedPos << 26) >> 38);
        int by = (int) ((packedPos << 52) >> 52);

        boolean worldDropped = in.readBoolean();
        double reqX = in.readDouble();
        double reqY = in.readDouble();
        double reqZ = in.readDouble();
        int sampleRate = readVarInt(in);
        float volume = in.readFloat();
        if (sampleRate < 8000 || sampleRate > 96000 || !Float.isFinite(volume)) return;

        TrackMeta meta = readTrackMeta(in);
        Location center;
        int radius;
        boolean dropped = false;
        BoomboxBinding binding = null;

        if (sourceType == SOURCE_STATION) {
            center = deviceAccess != null ? deviceAccess.stationAudioCenter(player.getWorld(), bx, by, bz, player) : null;
            if (center == null) return;
            radius = STATION_RADIUS;
            stopStationAt(player.getWorld(), center);
        } else {
            radius = BOOMBOX_RADIUS;
            if (pending != null && pending.clientId() == clientId && tick - pending.tick() <= 20) {
                if (deviceAccess != null && (!worldDropped || isFinite(reqX, reqY, reqZ))) {
                    Location placed = worldDropped ? new Location(player.getWorld(), reqX, reqY, reqZ) : null;
                    binding = deviceAccess.bindBoombox(player, pending.id(), placed);
                }
                if (binding == null) {
                    sendBoomboxSource(player, clientId, null, false);
                    return;
                }
                center = binding.relayPosition();
            } else {
                boolean allowed = player.isOp() || (deviceAccess != null && deviceAccess.hasAntennaBoombox(player));
                if (!allowed) return;
                Location playerLoc = player.getLocation().add(0, 1, 0);
                if (worldDropped && isFinite(reqX, reqY, reqZ)) {
                    Location candidate = new Location(player.getWorld(), reqX, reqY, reqZ);
                    if (candidate.distanceSquared(playerLoc) <= MAX_DROP_DIST_SQ) {
                        center = candidate;
                        dropped = true;
                    } else {
                        center = playerLoc;
                    }
                } else {
                    center = playerLoc;
                }
            }
        }
        lastStart.put(owner, tick);
        stop(owner);
        Stream stream = new Stream(
            player, clientId, nextRelayId++, (byte) sourceType,
            center, dropped, radius, sampleRate, Math.clamp(volume, 0f, 1f), meta, tick
        );
        stream.boombox = binding;
        streams.put(owner, stream);
        if (binding != null) {
            stream.personal = binding.personal(player);
            sendBoomboxSource(player, clientId, center, stream.personal);
        }
        refresh(stream, false);
    }

    private void update(Player player, Stream stream, DataInputStream in) throws IOException {
        boolean worldDropped = in.readBoolean();
        double reqX = in.readDouble();
        double reqY = in.readDouble();
        double reqZ = in.readDouble();
        float volume = in.readFloat();
        boolean paused = in.readBoolean();
        if (!Float.isFinite(volume) || in.available() != 0) return;

        stream.volume = Math.clamp(volume, 0f, 1f);
        if (stream.requestedPause == null || stream.requestedPause == paused) {
            stream.requestedPause = null;
            setPaused(stream, paused);
        }

        if (stream.sourceType == SOURCE_BOOMBOX && stream.boombox == null) {
            Location playerLoc = player.getLocation().add(0, 1, 0);
            if (worldDropped && isFinite(reqX, reqY, reqZ)) {
                Location candidate = new Location(player.getWorld(), reqX, reqY, reqZ);
                if (candidate.distanceSquared(playerLoc) <= MAX_DROP_DIST_SQ) {
                    stream.dropped = true;
                    stream.center = candidate;
                } else {
                    stream.dropped = false;
                    stream.center = playerLoc;
                }
            } else {
                stream.dropped = false;
                stream.center = playerLoc;
            }
        }
        broadcastUpdate(stream);
    }

    private void chunk(Stream stream, DataInputStream in) throws IOException {
        int sequence = readVarInt(in);
        int size = readVarInt(in);
        if (stream.paused || stream.tokens == 0 || sequence <= stream.lastSequence
            || size <= 0 || size > MAX_CHUNK_BYTES || (size % BLOCK_BYTES) != 0
            || in.available() != size) return;
        byte[] audio = in.readNBytes(size);
        stream.tokens--;
        stream.lastSequence = sequence;
        stream.lastChunk = tick;

        while (stream.ring.size() >= RING_SIZE) stream.ring.pollFirst();
        stream.ring.addLast(new BufferedChunk(sequence, audio));

        broadcast(stream, CHUNK_OUT, packet(out -> {
            writeVarInt(out, stream.relayId);
            writeVarInt(out, sequence);
            writeVarInt(out, size);
            out.write(audio);
        }));
    }

    private void tick() {
        tick++;
        pendingBindings.values().removeIf(binding -> tick - binding.tick() > 20);
        for (Stream stream : new ArrayList<>(streams.values())) {
            if (!stream.owner.isOnline() || stream.owner.getWorld() != stream.world
                || (!stream.paused && tick - stream.lastChunk > 200)) {
                stop(stream.owner.getUniqueId());
                continue;
            }
            if (stream.boombox != null) {
                Location position = stream.boombox.relayPosition();
                if (position == null || position.getWorld() != stream.world) {
                    stop(stream.owner.getUniqueId());
                    continue;
                }
                boolean personal = stream.boombox.personal(stream.owner);
                if (personal != stream.personal || (!personal && !position.equals(stream.center))) {
                    sendBoomboxSource(stream.owner, stream.clientId, position, personal);
                }
                stream.personal = personal;
                stream.center = position;
            }
            stream.tokens = Math.min(16, stream.tokens + 2);
            if (tick % 4 == 0) refresh(stream, true);
        }
    }

    private void refresh(Stream stream, boolean sendUpdate) {
        if (stream.sourceType == SOURCE_BOOMBOX && stream.boombox == null && !stream.dropped) {
            stream.center = stream.owner.getLocation().add(0, 1, 0);
        }
        Location center = stream.center;
        double radiusSq = (double) stream.radius * stream.radius;
        Set<Player> nearby = new HashSet<>();
        for (Player listener : center.getWorld().getPlayers()) {
            if (listener == stream.owner || !listener.getListeningPluginChannels().containsAll(OUTGOING)
                || listener.getLocation().add(0, 1, 0).distanceSquared(center) > radiusSq) continue;
            nearby.add(listener);
            if (!stream.listeners.contains(listener)) {
                listener.sendPluginMessage(plugin, START_OUT, packet(out -> {
                    writeVarInt(out, stream.relayId);
                    out.writeByte(stream.sourceType);
                    writePosition(out, center);
                    writeVarInt(out, stream.sampleRate);
                    out.writeFloat(stream.volume);
                    out.writeBoolean(stream.paused);
                    writeString(out, stream.meta.sha256());
                    writeString(out, stream.meta.sourceUrl());
                    writeString(out, stream.meta.source());
                    writeString(out, stream.meta.artist());
                    writeString(out, stream.meta.title());
                    writeVarInt(out, stream.meta.durationSec());
                    out.writeInt(stream.meta.labelColor());
                }));
                for (BufferedChunk bc : stream.ring) {
                    listener.sendPluginMessage(plugin, CHUNK_OUT, packet(out -> {
                        writeVarInt(out, stream.relayId);
                        writeVarInt(out, bc.seq());
                        writeVarInt(out, bc.audio().length);
                        out.write(bc.audio());
                    }));
                }
            }
        }
        for (Player listener : stream.listeners) {
            if (!nearby.contains(listener)) sendStop(listener, stream);
        }
        stream.listeners = nearby;
        if (sendUpdate) broadcastUpdate(stream);
    }

    private void broadcastUpdate(Stream stream) {
        broadcast(stream, UPDATE_OUT, packet(out -> {
            writeVarInt(out, stream.relayId);
            writePosition(out, stream.center);
            out.writeFloat(stream.volume);
            out.writeBoolean(stream.paused);
        }));
    }

    private Stream stationAt(Location center) {
        for (Stream stream : streams.values()) {
            if (stream.sourceType == SOURCE_STATION && stream.center.equals(center)) return stream;
        }
        return null;
    }

    boolean toggleStation(Location center) {
        Stream stream = stationAt(center);
        if (stream == null) return false;
        if (!stream.owner.getListeningPluginChannels().contains(PAUSE_OUT)) return true;
        boolean paused = !stream.paused;
        stream.requestedPause = paused;
        setPaused(stream, paused);
        broadcastUpdate(stream);
        stream.owner.sendPluginMessage(plugin, PAUSE_OUT, packet(out -> {
            writeVarInt(out, stream.clientId);
            out.writeBoolean(paused);
        }));
        return true;
    }

    StationState stationState(Location center) {
        Stream stream = stationAt(center);
        if (stream == null) return null;
        long elapsed = stream.elapsedTicks + (stream.paused ? 0 : tick - stream.resumedAt);
        return new StationState(stream.meta, stream.paused, (int) (elapsed / 20), stream.queue);
    }

    private void setPaused(Stream stream, boolean paused) {
        if (stream.paused == paused) return;
        if (paused) stream.elapsedTicks += tick - stream.resumedAt;
        else stream.lastChunk = stream.resumedAt = tick;
        stream.paused = paused;
    }

    private void readStationQueue(Stream stream, DataInputStream in) throws IOException {
        if (stream.sourceType != SOURCE_STATION) return;
        int number = readVarInt(in);
        int total = readVarInt(in);
        int count = in.readUnsignedByte();
        if (number < 0 || total < number || total > 200 || count > 5) return;
        int[] numbers = new int[count];
        String[] labels = new String[count];
        for (int i = 0; i < count; i++) {
            numbers[i] = readVarInt(in);
            if (numbers[i] < 1 || numbers[i] > total) return;
            labels[i] = readString(in, 768).replaceAll("[\\p{Cntrl}]", " ");
        }
        if (in.available() == 0) stream.queue = new StationQueue(number, total, numbers, labels);
    }

    record StationState(TrackMeta track, boolean paused, int elapsed, StationQueue queue) {}
    record StationQueue(int number, int total, int[] numbers, String[] labels) {}

    void stopStation(Location center) {
        Stream stream = stationAt(center);
        if (stream != null) stop(stream.owner.getUniqueId());
    }

    private void stopStationAt(World world, Location center) {
        for (Stream s : new ArrayList<>(streams.values())) {
            if (s.sourceType == SOURCE_STATION && s.world == world
                && s.center.distanceSquared(center) < 1.0) {
                stop(s.owner.getUniqueId());
            }
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        stop(playerId);
        lastStart.remove(playerId);
        pendingBindings.remove(playerId);
        for (Stream stream : streams.values()) stream.listeners.remove(event.getPlayer());
    }

    void stopBoombox(BoomboxBinding binding) {
        for (Stream stream : streams.values()) {
            if (stream.boombox == binding) {
                stop(stream.owner.getUniqueId());
                return;
            }
        }
    }

    private void sendBoomboxSource(Player owner, int clientId, Location position, boolean personal) {
        if (!owner.isOnline() || !owner.getListeningPluginChannels().contains(SOURCE_OUT)) return;
        owner.sendPluginMessage(plugin, SOURCE_OUT, packet(out -> {
            writeVarInt(out, clientId);
            out.writeByte(position == null ? 0 : personal ? 1 : 2);
            if (position != null && !personal) writePosition(out, position);
        }));
    }

    private void stop(UUID owner) {
        Stream stream = streams.remove(owner);
        if (stream != null) {
            for (Player listener : stream.listeners) sendStop(listener, stream);
            if (stream.boombox != null) {
                stream.boombox.close();
                sendBoomboxSource(stream.owner, stream.clientId, null, false);
            }
            if (stream.sourceType == SOURCE_STATION && stream.owner.isOnline()
                && stream.owner.getListeningPluginChannels().contains(PAUSE_OUT)) {
                stream.owner.sendPluginMessage(plugin, PAUSE_OUT, packet(out -> {
                    writeVarInt(out, stream.clientId);
                    out.writeByte(2);
                }));
            }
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

    private static TrackMeta readTrackMeta(DataInputStream in) throws IOException {
        if (in.available() <= 0) {
            return new TrackMeta("", "", "local", "", "Custom Discs Radio", 0, 0xE0E0E0);
        }
        String sha256 = readString(in, 128);
        String sourceUrl = readString(in, 512);
        String source = readString(in, 32);
        String artist = readString(in, 128);
        String title = readString(in, 128);
        int durationSec = Math.max(0, Math.min(36000, readVarInt(in)));
        int labelColor = in.readInt();
        return new TrackMeta(sha256, sourceUrl, source.isBlank() ? "online" : source,
            artist, title.isBlank() ? "Custom Discs Radio" : title, durationSec, labelColor);
    }

    private static boolean isFinite(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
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

    private static String readString(DataInputStream in, int maxBytes) throws IOException {
        int len = readVarInt(in);
        if (len < 0 || len > 1024 || in.available() < len) {
            throw new IOException("Invalid string length");
        }
        byte[] bytes = in.readNBytes(len);
        String s = new String(bytes, StandardCharsets.UTF_8);
        return s.length() > maxBytes ? s.substring(0, maxBytes) : s;
    }

    static void writeString(DataOutputStream out, String value) throws IOException {
        byte[] encoded = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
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

    record TrackMeta(
        String sha256, String sourceUrl, String source,
        String artist, String title, int durationSec, int labelColor
    ) {}

    private record BufferedChunk(int seq, byte[] audio) {}

    private static final class Stream {
        final Player owner;
        final World world;
        final int clientId;
        final int relayId;
        final byte sourceType;
        final int radius;
        final int sampleRate;
        final TrackMeta meta;
        Location center;
        BoomboxBinding boombox;
        boolean personal;
        boolean dropped;
        Set<Player> listeners = new HashSet<>();
        final Deque<BufferedChunk> ring = new ArrayDeque<>(RING_SIZE);
        long lastChunk;
        int lastSequence = -1;
        int tokens = 16;
        float volume;
        boolean paused;
        Boolean requestedPause;
        long resumedAt;
        long elapsedTicks;
        StationQueue queue = new StationQueue(0, 0, new int[0], new String[0]);

        Stream(Player owner, int clientId, int relayId, byte sourceType, Location center,
               boolean dropped, int radius, int sampleRate, float volume, TrackMeta meta, long tick) {
            this.owner = owner;
            this.world = owner.getWorld();
            this.clientId = clientId;
            this.relayId = relayId;
            this.sourceType = sourceType;
            this.center = center;
            this.dropped = dropped;
            this.radius = radius;
            this.sampleRate = sampleRate;
            this.volume = volume;
            this.meta = meta;
            this.lastChunk = tick;
            this.resumedAt = tick;
        }
    }
}
