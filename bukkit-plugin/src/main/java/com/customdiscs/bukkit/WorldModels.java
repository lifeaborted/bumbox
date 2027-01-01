package com.customdiscs.bukkit;

import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class WorldModels implements Listener, PluginMessageListener {
    static final String CHANNEL = "customdiscs:bukkit_display_v2";
    private static final int RADIUS = 48;
    private final Map<ChunkKey, Set<Mark>> chunks = new HashMap<>();
    private final Map<Mark, ItemDisplay> displays = new HashMap<>();
    private final Set<UUID> displayIds = new HashSet<>();
    private final Map<UUID, Set<Mark>> shown = new HashMap<>();
    private final DeviceItems items;
    private final CustomDiscsPlugin plugin;
    private boolean refreshScheduled;
    private final Set<UUID> panels = new HashSet<>();
    private final java.util.function.BiConsumer<TileState, org.bukkit.persistence.PersistentDataContainer> displayState;

    WorldModels(CustomDiscsPlugin plugin, DeviceItems items,
                java.util.function.BiConsumer<TileState, org.bukkit.persistence.PersistentDataContainer> displayState) {
        this.displayState = displayState;
        this.plugin = plugin;
        this.items = items;
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, CHANNEL, this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::sync, 1, 10);
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            for (var world : plugin.getServer().getWorlds()) {
                for (Chunk chunk : world.getLoadedChunks()) {
                    if (chunk.isEntitiesLoaded()) clearUntracked(java.util.List.of(chunk.getEntities()));
                }
            }
        });
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] payload) {
        if (payload.length != 1 || (payload[0] != 1 && payload[0] != 2)) return;
        shown.putIfAbsent(player.getUniqueId(), Set.of());
        if (payload[0] == 2) panels.add(player.getUniqueId());
    }

    boolean subscribed(Player player) {
        return shown.containsKey(player.getUniqueId());
    }

    boolean panels(Player player) {
        return panels.contains(player.getUniqueId());
    }

    void changed(Block block) {
        chunks.remove(new ChunkKey(block.getWorld().getUID(), block.getX() >> 4, block.getZ() >> 4));
        if (refreshScheduled) return;
        refreshScheduled = true;
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            refreshScheduled = false;
            sync();
        });
    }

    void removed(Block block) {
        displays.entrySet().removeIf(entry -> {
            if (!entry.getKey().position.getBlock().equals(block)) return false;
            removeDisplay(entry.getValue());
            return true;
        });
        changed(block);
    }

    @EventHandler
    public void unload(ChunkUnloadEvent event) {
        Chunk chunk = event.getChunk();
        chunks.remove(new ChunkKey(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ()));
    }

    @EventHandler
    public void loadEntities(EntitiesLoadEvent event) {
        clearUntracked(event.getEntities());
    }

    @EventHandler
    public void unloadEntities(EntitiesUnloadEvent event) {
        var unloading = new HashSet<>(event.getEntities());
        displays.entrySet().removeIf(entry -> {
            if (!unloading.contains(entry.getValue())) return false;
            removeDisplay(entry.getValue());
            return true;
        });
    }

    private void clearUntracked(Iterable<org.bukkit.entity.Entity> entities) {
        for (var entity : entities) {
            if (entity instanceof ItemDisplay display && !displayIds.contains(display.getUniqueId())
                && display.getItemStack().hasItemMeta()
                && items.data(display.getItemStack()).has(items.worldModel, PersistentDataType.BYTE)) {
                removeDisplay(display);
            }
        }
    }

    private void removeDisplay(ItemDisplay display) {
        if (plugin.isEnabled()) {
            for (Player player : display.getTrackedBy()) player.hideEntity(plugin, display);
        }
        displayIds.remove(display.getUniqueId());
        display.remove();
    }

    @EventHandler
    public void changeWorld(PlayerChangedWorldEvent event) {
        shown.computeIfPresent(event.getPlayer().getUniqueId(), (id, marks) -> Set.of());
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        shown.remove(event.getPlayer().getUniqueId());
        panels.remove(event.getPlayer().getUniqueId());
    }

    void close() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            for (Mark mark : shown.getOrDefault(player.getUniqueId(), Set.of())) restore(player, mark);
        }
        displays.values().forEach(this::removeDisplay);
        displays.clear();
    }

    private void sync() {
        Set<Mark> needed = new HashSet<>();
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            UUID id = player.getUniqueId();
            Set<Mark> previous = shown.get(id);
            if (previous == null) continue;

            var world = player.getWorld();
            var position = player.getLocation();
            int centerX = position.getBlockX() >> 4;
            int centerZ = position.getBlockZ() >> 4;
            int chunksRadius = Math.min(RADIUS / 16, world.getViewDistance());
            Set<Mark> nearby = new HashSet<>();
            for (int x = centerX - chunksRadius; x <= centerX + chunksRadius; x++) {
                for (int z = centerZ - chunksRadius; z <= centerZ + chunksRadius; z++) {
                    if (!world.isChunkLoaded(x, z)) continue;
                    var key = new ChunkKey(world.getUID(), x, z);
                    for (Mark mark : chunks.computeIfAbsent(key, k -> scan(world.getChunkAt(k.x, k.z)))) {
                        if (mark.position.distanceSquared(position) <= RADIUS * RADIUS
                            && stillExists(mark)) nearby.add(mark);
                    }
                }
            }

            for (Mark mark : previous) {
                if (!nearby.contains(mark)) restore(player, mark);
            }
            for (Mark mark : nearby) {
                ItemDisplay display = displays.compute(mark, (key, existing) -> {
                    if (existing != null && existing.isValid()) return existing;
                    if (existing != null) removeDisplay(existing);
                    return spawn(key);
                });
                if (!player.canSee(display)) player.showEntity(plugin, display);
                player.sendBlockChange(mark.position, Material.BARRIER.createBlockData());
            }
            needed.addAll(nearby);
            shown.put(id, nearby);
        }
        displays.entrySet().removeIf(entry -> {
            if (needed.contains(entry.getKey())) {
                updateDisplay(entry.getKey(), entry.getValue());
                return false;
            }
            removeDisplay(entry.getValue());
            return true;
        });
    }

    private ItemDisplay spawn(Mark mark) {
        var center = mark.position.clone().add(.5, .5, .5);
        float yaw = 180f + 22.5f * mark.rotation;
        center.setYaw(yaw);
        ItemDisplay display = center.getWorld().spawn(center, ItemDisplay.class, entity -> {
            var stack = items.create(mark.kind);
            var meta = stack.getItemMeta();
            var data = meta.getPersistentDataContainer();
            data.set(items.worldModel, PersistentDataType.BYTE, (byte) 1);
            if (mark.part >= 0) data.set(items.part, PersistentDataType.INTEGER, mark.part);
            stack.setItemMeta(meta);
            entity.setPersistent(false);
            entity.setVisibleByDefault(false);
            entity.setItemStack(stack);
            entity.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            entity.setDisplayWidth(mark.kind == DeviceItems.Kind.PLAYER && mark.part == 0 ? 4f : 1.5f);
            entity.setDisplayHeight(mark.kind == DeviceItems.Kind.PLAYER && mark.part == 0 ? 2f : 1.5f);
        });
        displayIds.add(display.getUniqueId());
        display.setRotation(yaw, 0);
        return display;
    }

    private void updateDisplay(Mark mark, ItemDisplay display) {
        if (mark.part != 0 || mark.kind != DeviceItems.Kind.PLAYER
            || !(mark.position.getBlock().getState() instanceof TileState tile)) return;
        var stack = items.create(mark.kind);
        var meta = stack.getItemMeta();
        var data = meta.getPersistentDataContainer();
        data.set(items.worldModel, PersistentDataType.BYTE, (byte) 1);
        data.set(items.part, PersistentDataType.INTEGER, mark.part);
        displayState.accept(tile, data);
        stack.setItemMeta(meta);
        if (!stack.equals(display.getItemStack())) display.setItemStack(stack);
    }

    private boolean stillExists(Mark mark) {
        var block = mark.position.getBlock();
        if (!(block.getState() instanceof TileState tile)) return false;
        var data = tile.getPersistentDataContainer();
        return items.kind(data) == mark.kind
            && data.getOrDefault(items.rotation, PersistentDataType.INTEGER, 0) == mark.rotation
            && data.getOrDefault(items.part, PersistentDataType.INTEGER, -1) == mark.part;
    }

    private void restore(Player player, Mark mark) {
        var display = displays.get(mark);
        if (display != null && plugin.isEnabled()) player.hideEntity(plugin, display);
        Location pos = mark.position;
        if (pos.getWorld() == player.getWorld()
            && pos.getWorld().isChunkLoaded(pos.getBlockX() >> 4, pos.getBlockZ() >> 4)) {
            player.sendBlockChange(pos, pos.getBlock().getBlockData());
        }
    }

    private Set<Mark> scan(Chunk chunk) {
        Set<Mark> result = new HashSet<>();
        for (var state : chunk.getTileEntities()) {
            if (!(state instanceof TileState tile)) continue;
            var data = tile.getPersistentDataContainer();
            var kind = items.kind(data);
            if (kind != null && kind.device()) {
                if (kind == DeviceItems.Kind.RECORDER && tile instanceof org.bukkit.block.Barrel barrel
                    && barrel.getSnapshotInventory().isEmpty()) {
                    Block block = tile.getBlock();
                    block.setType(Material.JUKEBOX, false);
                    TileState replacement = (TileState) block.getState();
                    data.copyTo(replacement.getPersistentDataContainer(), true);
                    replacement.update(true, false);
                }
                result.add(new Mark(tile.getLocation(), kind,
                    data.getOrDefault(items.rotation, PersistentDataType.INTEGER, 0),
                    data.getOrDefault(items.part, PersistentDataType.INTEGER, -1)));
            }
        }
        return result;
    }

    private record ChunkKey(UUID world, int x, int z) {}
    private record Mark(Location position, DeviceItems.Kind kind, int rotation, int part) {}
}
