package com.customdiscs.bukkit;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.TileState;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Item;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.NamespacedKey;
import java.nio.ByteBuffer;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.Keyed;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static com.customdiscs.bukkit.DeviceItems.Kind;

final class Devices implements Listener, RadioRelay.DeviceAccess {
    private final CustomDiscsPlugin plugin;
    private final DeviceItems items;
    private final RecordingStore recordings;
    private final DiscPlayback playback;
    private final WorldModels models;
    private final RadioRelay relay;
    private final Map<UUID, BoomboxSource> boomboxSources = new HashMap<>();
    private final Map<UUID, BoomboxSource> relayBoomboxes = new HashMap<>();
    private final Map<UUID, UUID> broadcasts = new HashMap<>();
    private static final String PANEL_CHANNEL = "customdiscs:bukkit_panel_v1";
    private static final int PANEL_STATE = 26;
    private static final int TRACK_LIMIT = 50;

    Devices(CustomDiscsPlugin plugin, RadioRelay relay) {
        this.relay = relay;
        this.plugin = plugin;
        items = new DeviceItems(plugin);
        playback = new DiscPlayback(plugin);
        recordings = new RecordingStore(plugin, this::recorderExists);
        models = new WorldModels(plugin, items, this::displayState);
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, PANEL_CHANNEL, this::control);
        items.registerRecipes();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            playback.tick();
            recordings.tick();
        }, 1, 1);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::updatePanels, 1, 5);
    }

    void close() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof DeviceMenu) player.closeInventory();
        }
        playback.stopAll();
        recordings.close();
        models.close();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void damageBlock(BlockDamageEvent event) {
        TileState block = tile(event.getBlock());
        if (block == null) return;
        Kind kind = items.kind(block.getPersistentDataContainer());
        if (event.getPlayer().isSneaking() && kind != Kind.RECORDER) event.setCancelled(true);
        else if (kind == Kind.BOOMBOX) event.setInstaBreak(true);
    }

    @EventHandler
    public void prepareCraft(PrepareItemCraftEvent event) {
        var inventory = event.getInventory();
        List<ItemStack> marked = Arrays.stream(inventory.getMatrix()).filter(stack -> items.kind(stack) != null).toList();
        if (!(event.getRecipe() instanceof Keyed recipe)
            || !recipe.getKey().getNamespace().equals(items.kind.getNamespace())) return;
        switch (recipe.getKey().getKey()) {
            case "antenna_upgrade" -> {
                ItemStack device = marked.stream().filter(stack -> {
                    Kind kind = items.kind(stack);
                    return kind == Kind.BOOMBOX || kind == Kind.PLAYER;
                }).findFirst().orElse(null);
                boolean antenna = marked.stream().anyMatch(stack -> items.kind(stack) == Kind.ANTENNA);
                if (device == null || !antenna || marked.size() != 2 || enabled(items.data(device))) {
                    inventory.setResult(null);
                    return;
                }
                var result = device.clone();
                var meta = result.getItemMeta();
                meta.getPersistentDataContainer().set(items.antenna, PersistentDataType.BYTE, (byte) 1);
                result.setItemMeta(meta);
                inventory.setResult(result);
            }
            case "album_poster" -> {
                if (marked.size() != 4 || marked.stream().anyMatch(stack ->
                    items.kind(stack) != Kind.ALBUM || !items.tracks(stack).isEmpty())) {
                    inventory.setResult(null);
                }
            }
            default -> {
                if (!marked.isEmpty()) inventory.setResult(null);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void place(BlockPlaceEvent event) {
        Kind kind = items.kind(event.getItemInHand());
        if (kind == null) return;
        if (!kind.device() || !(event.getBlockPlaced().getState() instanceof TileState tile)) {
            event.setCancelled(true);
            return;
        }
        var data = tile.getPersistentDataContainer();
        items.data(event.getItemInHand()).copyTo(data, true);
        if (event.getPlayer().getGameMode() == org.bukkit.GameMode.CREATIVE) data.remove(items.id);
        items.ensureId(data);
        int rotation = Math.floorMod(Math.round(event.getPlayer().getLocation().getYaw() / 22.5f), 16);
        if (kind != Kind.BOOMBOX) rotation = Math.floorMod((rotation + 2) / 4 * 4, 16);
        if (kind == Kind.PLAYER) {
            for (int part = 1; part < 4; part++) {
                Block target = stationPart(tile.getBlock(), rotation, part);
                if (target.getY() >= target.getWorld().getMaxHeight() || !target.getType().isAir()
                    || !target.getWorld().getNearbyEntities(
                        org.bukkit.util.BoundingBox.of(target), entity -> entity instanceof Player
                            && ((Player) entity).getGameMode() != org.bukkit.GameMode.SPECTATOR).isEmpty()) {
                    event.setCancelled(true);
                    event.getPlayer().sendMessage("Проигрывателю нужно свободное место 2×2×1.");
                    return;
                }
            }
            data.set(items.part, PersistentDataType.INTEGER, 0);
        }
        data.set(items.rotation, PersistentDataType.INTEGER, rotation);
        if (!tile.update()) {
            event.setCancelled(true);
            return;
        }
        if (kind == Kind.PLAYER) {
            for (int part = 1; part < 4; part++) {
                Block target = stationPart(tile.getBlock(), rotation, part);
                target.setType(Material.JUKEBOX, false);
                TileState section = (TileState) target.getState();
                var sectionData = section.getPersistentDataContainer();
                data.copyTo(sectionData, true);
                sectionData.set(items.part, PersistentDataType.INTEGER, part);
                section.update();
                models.changed(target);
            }
        }
        models.changed(event.getBlockPlaced());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void followPlacement(BlockPlaceEvent event) {
        UUID previous = boomboxId(event.getItemInHand());
        if (previous == null || !(event.getBlockPlaced().getState() instanceof TileState tile)) return;
        Device placed = placed(tile);
        if (placed.kind != Kind.BOOMBOX) return;
        BoomboxSource online = relayBoomboxes.get(previous);
        if (online != null) {
            relayBoomboxes.remove(previous);
            online.id = placed.id;
            online.atBlock(placed.position);
            relayBoomboxes.put(placed.id, online);
        }
        BoomboxSource source = boomboxSources.get(previous);
        if (source == null) return;
        if (!previous.equals(placed.id)) {
            playback.move(previous, placed.id);
            boomboxSources.remove(previous);
            source.id = placed.id;
            boomboxSources.put(placed.id, source);
            UUID broadcast = broadcasts.remove(previous);
            if (broadcast != null) broadcasts.put(placed.id, broadcast);
        }
        source.atBlock(placed.position);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void followDrop(ItemSpawnEvent event) {
        Item item = event.getEntity();
        BoomboxSource source = boomboxSources.get(boomboxId(item.getItemStack()));
        if (source != null) source.onGround(item);
        BoomboxSource online = relayBoomboxes.get(boomboxId(item.getItemStack()));
        if (online != null) online.onGround(item);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void followPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player) || event.getRemaining() != 0) return;
        BoomboxSource source = boomboxSources.get(boomboxId(event.getItem().getItemStack()));
        if (source != null) source.carriedBy(player);
        BoomboxSource online = relayBoomboxes.get(boomboxId(event.getItem().getItemStack()));
        if (online != null) online.carriedBy(player);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void breakBlock(BlockBreakEvent event) {
        TileState device = origin(tile(event.getBlock()));
        if (device == null) return;
        event.setDropItems(false);
        var data = device.getPersistentDataContainer();
        UUID id = items.ensureId(data);
        boolean drops = event.getPlayer().getGameMode() != org.bukkit.GameMode.CREATIVE;
        if (items.kind(data) == Kind.PLAYER) relay.stopStation(stationCenter(device));
        if (items.kind(data) != Kind.BOOMBOX || !drops) playback.stop(id);
        if (!drops) {
            BoomboxSource online = relayBoomboxes.get(id);
            if (online != null) relay.stopBoombox(online);
        }
        if (data.has(items.part, PersistentDataType.INTEGER)) {
            int rotation = data.getOrDefault(items.rotation, PersistentDataType.INTEGER, 0);
            for (int part = 0; part < 4; part++) {
                Block target = stationPart(device.getBlock(), rotation, part);
                TileState section = tile(target);
                if (section == null || !hasId(section.getPersistentDataContainer(), id)) continue;
                models.removed(target);
                if (!target.equals(event.getBlock())) target.setType(Material.AIR, false);
            }
        } else {
            models.removed(event.getBlock());
        }
        if (drops) {
            event.getBlock().getWorld().dropItemNaturally(event.getBlock().getLocation(), fromData(data));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void protectExplosion(EntityExplodeEvent event) {
        event.blockList().removeIf(block -> tile(block) != null);
    }

    @EventHandler(ignoreCancelled = true)
    public void protectExplosion(BlockExplodeEvent event) {
        event.blockList().removeIf(block -> tile(block) != null);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void interact(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (event.getHand() == null || player.getGameMode() == org.bukkit.GameMode.SPECTATOR) return;
        Block clicked = event.getClickedBlock();
        TileState tile = origin(tile(clicked));
        Kind held = items.kind(event.getItem());
        if (event.getAction() == Action.LEFT_CLICK_BLOCK && player.isSneaking() && tile != null) {
            if (event.useInteractedBlock() == Event.Result.DENY) return;
            event.setCancelled(true);
            Device device = placed(tile);
            if (device.kind != Kind.RECORDER) toggle(player, device);
            return;
        }
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK && event.getAction() != Action.RIGHT_CLICK_AIR) return;
        if (clicked != null && event.useInteractedBlock() == Event.Result.DENY) return;
        if (tile != null) {
            event.setCancelled(true);
            if (event.getHand() != EquipmentSlot.HAND) return;
            Device device = placed(tile);
            if (device.kind == Kind.BOOMBOX && player.isSneaking()) {
                ItemStack recovered = fromData(tile.getPersistentDataContainer());
                if (player.getInventory().getItemInMainHand().getType().isAir()) {
                    player.getInventory().setItemInMainHand(recovered);
                } else if (player.getInventory().getItemInOffHand().getType().isAir()) {
                    player.getInventory().setItemInOffHand(recovered);
                } else if (player.getInventory().firstEmpty() >= 0) {
                    player.getInventory().setItem(player.getInventory().firstEmpty(), player.getInventory().getItemInMainHand());
                    player.getInventory().setItemInMainHand(recovered);
                } else {
                    player.sendMessage("Освободи место в инвентаре, чтобы забрать бумбокс.");
                    return;
                }
                clicked.setType(Material.AIR, false);
                models.removed(clicked);
                BoomboxSource source = boomboxSources.get(device.id);
                if (source != null) source.carriedBy(player);
                BoomboxSource online = relayBoomboxes.get(device.id);
                if (online != null) online.carriedBy(player);
            } else {
                open(player, device);
            }
        } else if (held == Kind.BOOMBOX && player.isSneaking()) {
            event.setCancelled(true);
            open(player, held(player, event.getHand(), Kind.BOOMBOX));
        } else if (held == Kind.ALBUM && event.getAction() == Action.RIGHT_CLICK_AIR) {
            event.setCancelled(true);
            open(player, held(player, event.getHand(), Kind.ALBUM));
        } else if (held == Kind.BLANK || held == Kind.DISC || held == Kind.ANTENNA) {
            event.setUseItemInHand(Event.Result.DENY);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void hangPoster(HangingPlaceEvent event) {
        if (items.kind(event.getItemStack()) == Kind.POSTER && event.getEntity() instanceof ItemFrame frame) {
            items.data(event.getItemStack()).copyTo(frame.getPersistentDataContainer(), true);
            frame.setItem(named(Material.PAPER, "Custom Discs"), false);
            frame.setItemDropChance(0);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void protectPoster(PlayerInteractEntityEvent event) {
        if (items.kind(event.getRightClicked().getPersistentDataContainer()) == Kind.POSTER) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void breakPoster(HangingBreakEvent event) {
        if (items.kind(event.getEntity().getPersistentDataContainer()) != Kind.POSTER) return;
        event.setCancelled(true);
        var entity = event.getEntity();
        entity.getWorld().dropItemNaturally(entity.getLocation(), items.create(Kind.POSTER));
        entity.remove();
    }

    private Device placed(TileState tile) {
        var data = tile.getPersistentDataContainer();
        return new Device(items.kind(data), items.ensureId(data), tile.getLocation(), null);
    }

    private TileState origin(TileState section) {
        if (section == null) return null;
        var data = section.getPersistentDataContainer();
        int part = data.getOrDefault(items.part, PersistentDataType.INTEGER, 0);
        if (part == 0) return section;
        int rotation = data.getOrDefault(items.rotation, PersistentDataType.INTEGER, 0);
        Block base = section.getBlock();
        if ((part & 2) != 0) base = base.getRelative(BlockFace.DOWN);
        if ((part & 1) != 0) base = base.getRelative(stationRight(rotation).getOppositeFace());
        TileState candidate = tile(base);
        return candidate != null && hasId(candidate.getPersistentDataContainer(), items.ensureId(data))
            ? candidate : null;
    }

    private static Block stationPart(Block base, int rotation, int part) {
        if ((part & 1) != 0) base = base.getRelative(stationRight(rotation));
        return (part & 2) != 0 ? base.getRelative(BlockFace.UP) : base;
    }

    private static BlockFace stationRight(int rotation) {
        return switch (rotation) {
            case 4 -> BlockFace.NORTH;
            case 8 -> BlockFace.EAST;
            case 12 -> BlockFace.SOUTH;
            default -> BlockFace.WEST;
        };
    }

    private Device held(Player player, EquipmentSlot hand, Kind kind) {
        ItemStack stack = player.getInventory().getItem(hand);
        var meta = stack.getItemMeta();
        UUID id = items.ensureId(meta.getPersistentDataContainer());
        stack.setItemMeta(meta);
        player.getInventory().setItem(hand, stack);
        return new Device(kind, id, null, hand);
    }

    private TileState tile(Block block) {
        if (block == null || (block.getType() != Material.JUKEBOX && block.getType() != Material.BARREL)
            || !(block.getState() instanceof TileState state)) return null;
        Kind kind = items.kind(state.getPersistentDataContainer());
        return kind != null && kind.device() ? state : null;
    }

    private boolean recorderExists(Location location, UUID id) {
        if (!chunkLoaded(location)) return false;
        TileState tile = tile(location.getBlock());
        return tile != null && items.kind(tile.getPersistentDataContainer()) == Kind.RECORDER
            && hasId(tile.getPersistentDataContainer(), id);
    }

    private void open(Player player, Device device) {
        var menu = new DeviceMenu(device, device.kind.device() && models.panels(player));
        String prefix = menu.originalPanel ? "Custom Discs UI · " : "Custom Discs · ";
        menu.inventory = plugin.getServer().createInventory(menu, 27, prefix + device.kind.title);
        refresh(player, menu);
        player.openInventory(menu.inventory);
    }

    private void refresh(Player player, DeviceMenu menu) {
        Stored state = stored(player, menu.device);
        if (state == null) return;
        Inventory inventory = menu.inventory;
        if (menu.originalPanel) {
            if (menu.device.kind != Kind.RECORDER) {
                var ids = tracks(state.data);
                boolean album = state.data.has(items.containsAlbum, PersistentDataType.BYTE);
                setIfDifferent(inventory, 0, ids.isEmpty() ? null : mediaItem(album ? Kind.ALBUM : Kind.DISC, ids));
                setIfDifferent(inventory, 1, enabled(state.data) ? items.create(Kind.ANTENNA) : null);
            }
            var marker = new ItemStack(Material.PAPER);
            var meta = marker.getItemMeta();
            var data = meta.getPersistentDataContainer();
            data.set(key("panel_most"), PersistentDataType.LONG, menu.token.getMostSignificantBits());
            data.set(key("panel_least"), PersistentDataType.LONG, menu.token.getLeastSignificantBits());
            writeState(state.data, data, menu.device.id);
            if (menu.device.kind == Kind.BOOMBOX) {
                data.set(items.id, PersistentDataType.STRING, menu.device.id.toString());
            }
            if ((menu.device.kind == Kind.PLAYER || menu.device.kind == Kind.BOOMBOX) && menu.device.position != null) {
                data.set(key("station_x"), PersistentDataType.INTEGER, menu.device.position.getBlockX());
                data.set(key("station_y"), PersistentDataType.INTEGER, menu.device.position.getBlockY());
                data.set(key("station_z"), PersistentDataType.INTEGER, menu.device.position.getBlockZ());
            }
            marker.setItemMeta(meta);
            setIfDifferent(inventory, PANEL_STATE, marker);
            return;
        }
        if (menu.device.kind == Kind.RECORDER) {
            inventory.setItem(11, named(Material.MUSIC_DISC_13, "Записать локальный файл"));
            inventory.setItem(13, named(Material.PAPER, "Сделать обложку альбома из бумаги"));
            inventory.setItem(15, named(Material.GRINDSTONE, "Очистить записанную пластинку"));
            return;
        }
        int count = tracks(state.data).size();
        inventory.setItem(10, named(Material.MUSIC_DISC_CAT, "Добавить пластинку из инвентаря"));
        inventory.setItem(12, named(Material.HOPPER, "Извлечь пластинку · " + count));
        if (menu.device.kind == Kind.ALBUM) return;
        inventory.setItem(14, named(Material.LEVER, playback.isPlaying(menu.device.id) ? "Пауза" : "Играть"));
        inventory.setItem(15, named(Material.ARROW, "Следующая запись"));
        inventory.setItem(16, named(Material.LIGHTNING_ROD, enabled(state.data) ? "Снять антенну" : "Установить антенну"));
    }

    @EventHandler
    public void inventoryClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof DeviceMenu menu)) return;
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (menu.originalPanel) {
            clickPanel(event, player, menu);
            return;
        }
        event.setCancelled(true);
        if (event.getRawSlot() < 0 || event.getRawSlot() >= 27) return;
        Device device = menu.device;
        Stored state = stored(player, device);
        if (state == null) return;
        int slot = event.getRawSlot();
        if (device.kind == Kind.RECORDER) {
            if (slot == 11) {
                recordings.arm(player, device.position, device.id, this::finishRecording);
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (!models.subscribed(player) && player.getOpenInventory().getTopInventory().getHolder() == menu) {
                        player.closeInventory();
                        player.sendMessage("Введи /customdiscsrecord путь_к_файлу. Нужна чистая пластинка в инвентаре.");
                    }
                });
            } else if (slot == 13) {
                replace(player, findMaterial(player, Material.PAPER), items.create(Kind.ALBUM));
            } else if (slot == 15) {
                replace(player, find(player, Kind.DISC), items.create(Kind.BLANK));
            }
            return;
        }
        if (slot == 10) insert(player, device, state);
        if (slot == 12) eject(player, device, state);
        if (device.kind != Kind.ALBUM) {
            if (slot == 14) toggle(player, device);
            if (slot == 15 && !tracks(state.data).isEmpty()) {
                playback.stop(device.id);
                int next = (state.data.getOrDefault(items.trackIndex, PersistentDataType.INTEGER, 0) + 1) % tracks(state.data).size();
                state.data.set(items.trackIndex, PersistentDataType.INTEGER, next);
                state.save.run();
                toggle(player, device);
            }
            if (slot == 16) antenna(player, state);
        }
        refresh(player, menu);
    }

    @EventHandler
    public void inventoryDrag(InventoryDragEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof DeviceMenu panel)) return;
        if (!panel.originalPanel) {
            event.setCancelled(true);
            return;
        }
        if (event.getRawSlots().stream().noneMatch(slot -> slot < 27)) return;
        if (event.getRawSlots().size() != 1 || !(event.getWhoClicked() instanceof Player player)) {
            event.setCancelled(true);
            return;
        }
        var entry = event.getNewItems().entrySet().iterator().next();
        int slot = entry.getKey();
        ItemStack stack = entry.getValue();
        Stored state = panelState(player, panel);
        if (state == null || slot > 1 || !accepts(panel, slot, stack) || stack.getAmount() > slotLimit(panel, slot)) {
            event.setCancelled(true);
            return;
        }
        ItemStack before = panel.inventory.getItem(slot);
        refresh(player, panel);
        if (!java.util.Objects.equals(before, panel.inventory.getItem(slot))) {
            event.setCancelled(true);
            return;
        }
        writeSlot(player, panel, state, slot, stack.clone());
    }

    @EventHandler
    public void disconnect(PlayerQuitEvent event) {
        recordings.cancel(event.getPlayer().getUniqueId());
    }

    private void updatePanels() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (!(player.getOpenInventory().getTopInventory().getHolder() instanceof DeviceMenu panel)
                || !panel.originalPanel) continue;
            if (panelState(player, panel) == null) player.closeInventory();
            else refresh(player, panel);
        }
    }

    private Stored panelState(Player player, DeviceMenu panel) {
        Location position = panel.device.position;
        if (position != null && (player.getWorld() != position.getWorld()
            || player.getLocation().distanceSquared(position.clone().add(.5, .5, .5)) > 64)) return null;
        return stored(player, panel.device);
    }

    private void control(String channel, Player player, byte[] payload) {
        if (payload.length != 18
            || !(player.getOpenInventory().getTopInventory().getHolder() instanceof DeviceMenu panel)
            || !panel.originalPanel) return;
        var buffer = ByteBuffer.wrap(payload);
        if (!panel.token.equals(new UUID(buffer.getLong(), buffer.getLong()))) return;
        Stored state = panelState(player, panel);
        if (state == null) return;
        int action = buffer.get();
        int argument = Byte.toUnsignedInt(buffer.get());
        if (panel.device.kind == Kind.RECORDER) {
            recorderAction(player, panel, action);
        } else {
            var ids = tracks(state.data);
            int current = index(state.data, ids.size());
            switch (action) {
                case 0 -> toggle(player, panel.device);
                case 1 -> { if (ids.size() > 1) select(player, panel.device, state, ids, Math.floorMod(current - 1, ids.size())); }
                case 2 -> { if (ids.size() > 1) select(player, panel.device, state, ids, (current + 1) % ids.size()); }
                case 3 -> playback.stop(panel.device.id);
                case 4 -> toggleFlag(state, items.shuffle);
                case 5 -> toggleFlag(state, items.repeat);
                case 10 -> { if (argument < ids.size()) select(player, panel.device, state, ids, argument); }
                case 11 -> { if (enabled(state.data)) armBroadcast(player, panel); }
                default -> { return; }
            }
        }
        refresh(player, panel);
    }

    private void recorderAction(Player player, DeviceMenu panel, int action) {
        ItemStack disc = panel.inventory.getItem(0);
        Kind kind = items.kind(disc);
        if (action == 6 || action == 7) {
            if (kind != Kind.BLANK && kind != Kind.DISC) return;
            List<String> previous = action == 7 && kind == Kind.DISC
                ? new ArrayList<>(List.of(items.tracks(disc).split(","))) : new ArrayList<>();
            if (previous.size() >= TRACK_LIMIT) return;
            ItemStack expected = disc.clone();
            recordings.arm(player, panel.device.position, panel.device.id, (owner, id) -> {
                if (owner.getOpenInventory().getTopInventory().getHolder() != panel
                    || !expected.equals(panel.inventory.getItem(0))) return false;
                previous.add(id.toString());
                panel.inventory.setItem(0, mediaItem(Kind.DISC, previous));
                owner.sendMessage("Запись завершена. Пластинка в слоте станка.");
                return true;
            });
        } else if (action == 8 && kind == Kind.DISC) {
            ItemStack paper = panel.inventory.getItem(1);
            if (paper == null || paper.getType() != Material.PAPER || items.kind(paper) != null) return;
            var cover = items.create(Kind.ALBUM);
            var meta = cover.getItemMeta();
            String title = recordings.metadata(items.tracks(disc).split(",", 2)[0]).title();
            if (!title.isBlank()) meta.setDisplayName(Kind.ALBUM.title + " · " + title);
            cover.setItemMeta(meta);
            var leftover = player.getInventory().addItem(cover);
            if (!leftover.isEmpty()) return;
            panel.inventory.setItem(1, remainder(paper, 1));
        } else if (action == 9 && kind == Kind.DISC) {
            recordings.cancel(player.getUniqueId());
            panel.inventory.setItem(0, items.create(Kind.BLANK));
        }
    }

    @EventHandler
    public void closePanel(InventoryCloseEvent event) {
        if (!(event.getInventory().getHolder() instanceof DeviceMenu panel)
            || !panel.originalPanel || panel.device.kind != Kind.RECORDER
            || !(event.getPlayer() instanceof Player player)) return;
        recordings.cancel(player.getUniqueId());
        for (int slot = 0; slot < 2; slot++) {
            ItemStack stack = panel.inventory.getItem(slot);
            if (empty(stack)) continue;
            panel.inventory.setItem(slot, null);
            player.getInventory().addItem(stack).values().forEach(leftover ->
                player.getWorld().dropItemNaturally(player.getLocation(), leftover));
        }
    }

    private void clickPanel(InventoryClickEvent event, Player player, DeviceMenu panel) {
        int raw = event.getRawSlot();
        if (event.getAction() == InventoryAction.COLLECT_TO_CURSOR) {
            event.setCancelled(true);
            return;
        }
        if (raw < 0) return;
        boolean top = raw < 27;
        if (!top && !event.isShiftClick()) return;
        event.setCancelled(true);
        Stored state = panelState(player, panel);
        if (state == null || (top && raw > 1)) return;
        // A second viewer may have changed the device since this view last synchronized.
        refresh(player, panel);

        if (!top) {
            ItemStack source = event.getCurrentItem();
            for (int slot = 0; slot < 2; slot++) {
                if (empty(panel.inventory.getItem(slot)) && accepts(panel, slot, source)) {
                    int count = Math.min(source.getAmount(), slotLimit(panel, slot));
                    writeSlot(player, panel, state, slot, amount(source, count));
                    event.setCurrentItem(remainder(source, count));
                    return;
                }
            }
            return;
        }

        ItemStack current = panel.inventory.getItem(raw);
        if (event.isShiftClick()) {
            if (empty(current)) return;
            ItemStack leftover = player.getInventory().addItem(current.clone()).get(0);
            if (!current.equals(leftover)) writeSlot(player, panel, state, raw, leftover);
            return;
        }

        int hotbar = event.getHotbarButton();
        boolean offhand = event.getClick() == ClickType.SWAP_OFFHAND;
        boolean swap = offhand || (event.getClick() == ClickType.NUMBER_KEY && hotbar >= 0);
        if (!swap && event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT) return;
        ItemStack input = swap ? player.getInventory().getItem(offhand ? 40 : hotbar) : event.getCursor();
        if (!empty(input) && !accepts(panel, raw, input)) return;
        if (empty(input) && empty(current)) return;
        int limit = slotLimit(panel, raw);
        boolean right = event.getClick() == ClickType.RIGHT;
        ItemStack newSlot;
        ItemStack newInput;
        if (empty(input)) {
            int count = right ? (current.getAmount() + 1) / 2 : current.getAmount();
            newSlot = remainder(current, count);
            newInput = amount(current, count);
        } else if (empty(current) || (limit > 1 && current.isSimilar(input) && !swap)) {
            int previous = empty(current) ? 0 : current.getAmount();
            int count = Math.min(right ? 1 : input.getAmount(), limit - previous);
            if (count == 0 || (swap && count != input.getAmount())) return;
            newSlot = amount(input, previous + count);
            newInput = remainder(input, count);
        } else {
            if (input.getAmount() > limit) return;
            newSlot = input.clone();
            newInput = current.clone();
        }
        writeSlot(player, panel, state, raw, newSlot);
        if (swap) player.getInventory().setItem(offhand ? 40 : hotbar, newInput);
        else event.getView().setCursor(newInput);
    }

    private boolean accepts(DeviceMenu panel, int slot, ItemStack stack) {
        if (empty(stack)) return false;
        Kind kind = items.kind(stack);
        if (panel.device.kind == Kind.RECORDER) {
            return slot == 0 ? kind == Kind.BLANK || kind == Kind.DISC
                : kind == null && stack.getType() == Material.PAPER;
        }
        return slot == 1 ? kind == Kind.ANTENNA
            : (kind == Kind.DISC || kind == Kind.ALBUM) && validRecordings(items.tracks(stack));
    }

    private boolean validRecordings(String value) {
        if (value.isBlank()) return false;
        String[] ids = value.split(",", -1);
        if (ids.length > TRACK_LIMIT) return false;
        for (String id : ids) if (recordings.metadata(id).seconds() <= 0) return false;
        return true;
    }

    private int slotLimit(DeviceMenu panel, int slot) {
        return panel.device.kind == Kind.RECORDER && slot == 1 ? 64 : 1;
    }

    private void writeSlot(Player player, DeviceMenu panel, Stored state, int slot, ItemStack stack) {
        if (panel.device.kind == Kind.RECORDER) {
            if (slot == 0) recordings.cancel(player.getUniqueId());
            panel.inventory.setItem(slot, stack);
            return;
        }
        var data = state.data;
        if (slot == 0) {
            playback.stop(panel.device.id);
            data.remove(items.trackIndex);
            data.remove(items.containsAlbum);
            if (empty(stack)) data.remove(items.media);
            else data.set(items.media, PersistentDataType.STRING, items.tracks(stack));
            if (items.kind(stack) == Kind.ALBUM) data.set(items.containsAlbum, PersistentDataType.BYTE, (byte) 1);
        } else if (empty(stack)) {
            data.remove(items.antenna);
            if (broadcasts.containsKey(panel.device.id)) playback.stop(panel.device.id);
        } else data.set(items.antenna, PersistentDataType.BYTE, (byte) 1);
        state.save.run();
        refresh(player, panel);
    }

    private static boolean empty(ItemStack stack) {
        return stack == null || stack.getType().isAir() || stack.getAmount() == 0;
    }

    private static ItemStack amount(ItemStack stack, int count) {
        if (count == 0) return null;
        ItemStack copy = stack.clone();
        copy.setAmount(count);
        return copy;
    }

    private static ItemStack remainder(ItemStack stack, int count) {
        return amount(stack, stack.getAmount() - count);
    }

    private static void setIfDifferent(Inventory inventory, int slot, ItemStack stack) {
        if (!java.util.Objects.equals(inventory.getItem(slot), stack)) inventory.setItem(slot, stack);
    }

    private NamespacedKey key(String name) {
        return new NamespacedKey(plugin, name);
    }

    private ItemStack mediaItem(Kind kind, List<String> ids) {
        var stack = items.create(kind);
        var meta = stack.getItemMeta();
        writeTracks(meta.getPersistentDataContainer(), ids);
        stack.setItemMeta(meta);
        return stack;
    }

    private void writeTracks(PersistentDataContainer data, List<String> ids) {
        data.set(items.media, PersistentDataType.STRING, String.join(",", ids));
        var metadata = ids.stream().map(recordings::metadata).toList();
        data.set(key("titles"), PersistentDataType.STRING,
            String.join("\n", metadata.stream().map(RecordingStore.Track::title).toList()));
        data.set(key("durations"), PersistentDataType.INTEGER_ARRAY,
            metadata.stream().mapToInt(RecordingStore.Track::seconds).toArray());
    }

    private static int nonnegativeIndex(PersistentDataContainer data, NamespacedKey key) {
        return Math.max(0, data.getOrDefault(key, PersistentDataType.INTEGER, 0));
    }

    private int index(PersistentDataContainer data, int length) {
        return length == 0 ? 0 : nonnegativeIndex(data, items.trackIndex) % length;
    }

    private void writeState(PersistentDataContainer source, PersistentDataContainer target, UUID id) {
        target.set(items.trackIndex, PersistentDataType.INTEGER, index(source, tracks(source).size()));
        target.set(key("playing"), PersistentDataType.BYTE, (byte) (playback.isPlaying(id) ? 1 : 0));
        target.set(key("paused"), PersistentDataType.BYTE, (byte) (playback.isPaused(id) ? 1 : 0));
        target.set(key("elapsed"), PersistentDataType.INTEGER, playback.elapsed(id));
        UUID broadcast = broadcasts.get(id);
        if (broadcast != null) {
            target.set(key("broadcast"), PersistentDataType.BYTE, (byte) 1);
            writeTracks(target, List.of(broadcast.toString()));
        }
        if (source.has(items.shuffle, PersistentDataType.BYTE)) target.set(items.shuffle, PersistentDataType.BYTE, (byte) 1);
        if (source.has(items.repeat, PersistentDataType.BYTE)) target.set(items.repeat, PersistentDataType.BYTE, (byte) 1);
        if (enabled(source)) target.set(items.antenna, PersistentDataType.BYTE, (byte) 1);
    }

    @Override
    public RadioRelay.BoomboxBinding bindBoombox(Player owner, UUID id, Location placed) {
        BoomboxSource box = new BoomboxSource(id);
        if (placed == null) {
            box.carriedBy(owner);
        } else {
            if (owner.getLocation().distanceSquared(placed) > 64 || !chunkLoaded(placed)) return null;
            TileState tile = tile(placed.getBlock());
            if (tile == null || items.kind(tile.getPersistentDataContainer()) != Kind.BOOMBOX) return null;
            box.atBlock(tile.getLocation());
        }
        Stored state = box.state();
        if (state == null || !enabled(state.data)) return null;
        BoomboxSource previous = relayBoomboxes.get(id);
        if (previous != null) relay.stopBoombox(previous);
        relayBoomboxes.put(id, box);
        return box;
    }

    @Override
    public boolean hasAntennaBoombox(Player player) {
        if (player == null) return false;
        for (ItemStack stack : player.getInventory().getContents()) {
            if (items.kind(stack) == Kind.BOOMBOX && enabled(items.data(stack))) {
                return true;
            }
        }
        for (BoomboxSource s : boomboxSources.values()) {
            if (s.carrier == player && s.state() != null && enabled(s.state().data)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Location stationAudioCenter(org.bukkit.World world, int x, int y, int z, Player requester) {
        if (world == null || requester == null) return null;
        Location loc = new Location(world, x, y, z);
        if (!chunkLoaded(loc)) return null;
        if (requester.getWorld() != world || requester.getLocation().distanceSquared(loc) > 64.0 * 64.0) {
            return null;
        }
        TileState origin = origin(tile(loc.getBlock()));
        if (origin == null) return null;
        var data = origin.getPersistentDataContainer();
        if (items.kind(data) != Kind.PLAYER || !enabled(data)) return null;
        return stationCenter(origin);
    }

    private Location stationCenter(TileState origin) {
        var data = origin.getPersistentDataContainer();
        int rotation = data.getOrDefault(items.rotation, PersistentDataType.INTEGER, 0);
        Block right = stationPart(origin.getBlock(), rotation, 1);
        return new Location(
            origin.getWorld(),
            (origin.getX() + right.getX()) * 0.5 + 0.5,
            origin.getY() + 0.75,
            (origin.getZ() + right.getZ()) * 0.5 + 0.5
        );
    }

    private void displayState(TileState tile, PersistentDataContainer target) {
        var source = tile.getPersistentDataContainer();
        String id = source.get(items.id, PersistentDataType.STRING);
        if (id == null) return;
        writeState(source, target, UUID.fromString(id));
        UUID broadcast = broadcasts.get(UUID.fromString(id));
        List<String> ids = broadcast == null ? tracks(source) : List.of(broadcast.toString());
        if (broadcast == null) writeTracks(target, ids);
        var live = enabled(source) ? relay.stationState(stationCenter(tile)) : null;
        if (live != null) {
            var track = live.track();
            target.set(key("broadcast"), PersistentDataType.BYTE, (byte) 1);
            target.set(key("playing"), PersistentDataType.BYTE, (byte) (live.paused() ? 0 : 1));
            target.set(key("paused"), PersistentDataType.BYTE, (byte) (live.paused() ? 1 : 0));
            target.set(key("elapsed"), PersistentDataType.INTEGER, live.elapsed());
            target.set(key("live_title"), PersistentDataType.STRING, track.title());
            target.set(key("live_artist"), PersistentDataType.STRING, track.artist());
            target.set(key("live_source"), PersistentDataType.STRING, track.source());
            target.set(key("live_duration"), PersistentDataType.INTEGER, track.durationSec());
            target.set(key("live_color"), PersistentDataType.INTEGER, track.labelColor());
            target.set(key("live_number"), PersistentDataType.INTEGER, live.queue().number());
            target.set(key("live_total"), PersistentDataType.INTEGER, live.queue().total());
            target.set(key("live_queue_numbers"), PersistentDataType.INTEGER_ARRAY, live.queue().numbers());
            target.set(key("live_queue_labels"), PersistentDataType.STRING, String.join("\n", live.queue().labels()));
            return;
        }
        var queue = new ArrayList<Integer>();
        if (ids.size() > 1) {
            var order = trackOrder(ids, source, UUID.fromString(id));
            int current = order.indexOf(index(source, ids.size()));
            boolean repeat = source.has(items.repeat, PersistentDataType.BYTE);
            for (int step = 1; step <= Math.min(5, ids.size() - 1); step++) {
                int next = current + step;
                if (next >= ids.size() && !repeat) break;
                queue.add(order.get(next % ids.size()));
            }
        }
        target.set(key("queue"), PersistentDataType.INTEGER_ARRAY, queue.stream().mapToInt(Integer::intValue).toArray());
    }

    private void toggleFlag(Stored stored, NamespacedKey flag) {
        if (stored.data.has(flag, PersistentDataType.BYTE)) stored.data.remove(flag);
        else stored.data.set(flag, PersistentDataType.BYTE, (byte) 1);
        stored.save.run();
    }

    private void select(Player player, Device device, Stored state, List<String> ids, int index) {
        playback.stop(device.id);
        state.data.set(items.trackIndex, PersistentDataType.INTEGER, index);
        state.save.run();
        startOrToggle(player, device, ids.get(index));
    }

    private void advance(Supplier<UUID> id, Supplier<Stored> lookup, Supplier<Location> position, BoomboxSource box) {
        Stored state = lookup.get();
        if (state == null) return;
        List<String> ids = tracks(state.data);
        if (ids.isEmpty()) return;
        int current = index(state.data, ids.size());
        boolean repeat = state.data.has(items.repeat, PersistentDataType.BYTE);
        var order = trackOrder(ids, state.data, id.get());
        int next = order.indexOf(current) + 1;
        if (next >= order.size() && !repeat) return;
        int selected = order.get(next % order.size());
        state.data.set(items.trackIndex, PersistentDataType.INTEGER, selected);
        state.save.run();
        try {
            startTrack(id, ids.get(selected), lookup, position, box);
            if (box != null) boomboxSources.put(box.id, box);
        } catch (IOException | IllegalArgumentException ex) {
            plugin.getLogger().warning("Could not start the next Custom Discs recording: " + ex.getMessage());
        }
    }

    private List<Integer> trackOrder(List<String> ids, PersistentDataContainer data, UUID device) {
        var order = new ArrayList<Integer>(ids.size());
        for (int i = 0; i < ids.size(); i++) order.add(i);
        if (data.has(items.shuffle, PersistentDataType.BYTE)) {
            java.util.Collections.shuffle(order, new java.util.Random(device.getLeastSignificantBits()));
            java.util.Collections.rotate(order, -order.indexOf(0));
        }
        return order;
    }

    private void insert(Player player, Device device, Stored state) {
        List<String> current = tracks(state.data);
        if (device.kind != Kind.ALBUM && !current.isEmpty()) return;
        int slot = find(player, Kind.DISC);
        if (slot < 0 && device.kind != Kind.ALBUM) slot = find(player, Kind.ALBUM);
        if (slot < 0) return;
        ItemStack selected = player.getInventory().getItem(slot);
        String audio = items.tracks(selected);
        if (audio.isEmpty() || current.size() >= 50) return;
        current.addAll(List.of(audio.split(",")));
        state.data.set(items.media, PersistentDataType.STRING, String.join(",", current));
        if (items.kind(selected) == Kind.ALBUM) state.data.set(items.containsAlbum, PersistentDataType.BYTE, (byte) 1);
        state.save.run();
        consume(player, slot);
    }

    private void eject(Player player, Device device, Stored state) {
        List<String> current = tracks(state.data);
        if (current.isEmpty() || player.getInventory().firstEmpty() < 0) return;
        ItemStack output;
        if (device.kind == Kind.ALBUM) {
            output = items.create(Kind.DISC, current.removeLast());
        } else {
            boolean album = state.data.has(items.containsAlbum, PersistentDataType.BYTE);
            output = items.create(album ? Kind.ALBUM : Kind.DISC, String.join(",", current));
            current.clear();
            state.data.remove(items.trackIndex);
            state.data.remove(items.containsAlbum);
            playback.stop(device.id);
        }
        state.data.set(items.media, PersistentDataType.STRING, String.join(",", current));
        state.save.run();
        player.getInventory().addItem(output);
    }

    private void antenna(Player player, Stored state) {
        if (enabled(state.data)) {
            if (player.getInventory().firstEmpty() < 0) return;
            player.getInventory().addItem(items.create(Kind.ANTENNA));
            state.data.remove(items.antenna);
        } else {
            int slot = find(player, Kind.ANTENNA);
            if (slot < 0) return;
            consume(player, slot);
            state.data.set(items.antenna, PersistentDataType.BYTE, (byte) 1);
        }
        state.save.run();
    }

    private void toggle(Player player, Device device) {
        Stored state = stored(player, device);
        if (state == null) return;
        if (device.kind == Kind.PLAYER && enabled(state.data)) {
            TileState station = tile(device.position.getBlock());
            if (station != null && relay.toggleStation(stationCenter(station))) return;
        }
        List<String> tracks = tracks(state.data);
        if (broadcasts.containsKey(device.id)) {
            playback.togglePause(device.id);
            return;
        }
        if (tracks.isEmpty()) {
            player.sendMessage("Вставь записанную пластинку или запусти эфир через антенну.");
            return;
        }
        startOrToggle(player, device, tracks.get(index(state.data, tracks.size())));
    }

    private void armBroadcast(Player player, DeviceMenu panel) {
        recordings.arm(player, owner -> {
            Stored state = panelState(owner, panel);
            return state != null && enabled(state.data);
        }, (owner, recording) -> startBroadcast(owner, panel.device, recording));
    }

    private boolean startBroadcast(Player owner, Device device, UUID recording) {
        playback.stop(device.id);
        BoomboxSource box = device.kind == Kind.BOOMBOX ? boomboxSource(owner, device) : null;
        Supplier<UUID> id = box == null ? () -> device.id : () -> box.id;
        Supplier<Location> location = box != null ? box::position : () -> stored(owner, device) == null
            ? null : device.position.clone().add(.5, .5, .5);
        try {
            playback.start(device.id, recordings.file(recording), () -> {
                Stored state = box != null ? box.state() : stored(owner, device);
                if (state == null && box != null) return box.position();
                return state != null && enabled(state.data) ? location.get() : null;
            }, box == null ? 64 : 16, () -> {}, () -> {
                broadcasts.remove(id.get(), recording);
                if (box != null) boomboxSources.remove(id.get(), box);
                recordings.deleteBroadcast(recording);
            });
            broadcasts.put(device.id, recording);
            owner.sendMessage("Антенна передаёт эфир.");
            return true;
        } catch (IOException ex) {
            if (box != null) boomboxSources.remove(box.id, box);
            return false;
        }
    }

    private void startOrToggle(Player player, Device device, String recording) {
        if (playback.isPlaying(device.id) || playback.isPaused(device.id)) {
            playback.togglePause(device.id);
            return;
        }
        BoomboxSource box = device.kind == Kind.BOOMBOX ? boomboxSource(player, device) : null;
        Supplier<Stored> state = box != null ? box::state : () -> stored(player, device);
        Supplier<Location> position = box != null ? box::position : () -> state.get() == null
            ? null : device.position.clone().add(.5, .5, .5);
        Supplier<UUID> id = box != null ? () -> box.id : () -> device.id;
        try {
            startTrack(id, recording, state, position, box);
        } catch (IOException | IllegalArgumentException ex) {
            if (box != null) boomboxSources.remove(box.id, box);
            player.sendMessage("Файл этой пластинки не найден на сервере.");
        }
    }

    private void startTrack(Supplier<UUID> id, String recording, Supplier<Stored> state,
                            Supplier<Location> position, BoomboxSource box) throws IOException {
        playback.start(id.get(), recordings.file(UUID.fromString(recording)), position, box != null ? 16 : 64,
            () -> advance(id, state, position, box), () -> {
                if (box != null) boomboxSources.remove(box.id, box);
            });
    }

    private BoomboxSource boomboxSource(Player player, Device device) {
        BoomboxSource box = new BoomboxSource(device.id);
        if (device.position != null) box.atBlock(device.position);
        else box.carriedBy(player);
        boomboxSources.put(device.id, box);
        return box;
    }

    private UUID boomboxId(ItemStack stack) {
        if (items.kind(stack) != Kind.BOOMBOX) return null;
        String id = items.data(stack).get(items.id, PersistentDataType.STRING);
        try {
            return id == null ? null : UUID.fromString(id);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private final class BoomboxSource implements RadioRelay.BoomboxBinding {
        UUID id;
        Location block;
        Item drop;
        Player carrier;
        Location lastPosition;
        int missingTicks;

        BoomboxSource(UUID id) {
            this.id = id;
        }

        void atBlock(Location position) {
            block = position;
            drop = null;
            carrier = null;
        }

        void onGround(Item item) {
            block = null;
            drop = item;
            carrier = null;
        }

        void carriedBy(Player player) {
            block = null;
            drop = null;
            carrier = player;
        }

        @Override
        public Location relayPosition() {
            Stored state = state();
            return state != null && !enabled(state.data) ? null : position();
        }

        @Override
        public boolean personal(Player owner) {
            return carrier == owner;
        }

        @Override
        public void close() {
            relayBoomboxes.remove(id, this);
        }

        Location position() {
            if (state() != null) {
                lastPosition = drop != null ? drop.getLocation()
                    : block != null ? block.clone().add(.5, .5, .5) : carrier.getLocation().add(0, 1, 0);
                missingTicks = 0;
            } else if (++missingTicks > 5) {
                return null;
            }
            return lastPosition;
        }

        Stored state() {
            if (block != null) return stored(null, new Device(Kind.BOOMBOX, id, block, null));
            if (drop != null) {
                if (!drop.isValid()) return null;
                return stackState(drop.getItemStack(), drop::setItemStack);
            }
            if (carrier == null || !carrier.isOnline()) return null;
            var inventory = carrier.getInventory();
            for (int slot = 0; slot < inventory.getSize(); slot++) {
                int index = slot;
                Stored result = stackState(inventory.getItem(slot), stack -> inventory.setItem(index, stack));
                if (result != null) return result;
            }
            return null;
        }

        private Stored stackState(ItemStack stack, java.util.function.Consumer<ItemStack> save) {
            if (!id.equals(boomboxId(stack))) return null;
            var meta = stack.getItemMeta();
            return new Stored(meta.getPersistentDataContainer(), () -> {
                stack.setItemMeta(meta);
                save.accept(stack);
            });
        }
    }

    private Stored stored(Player player, Device device) {
        if (device.position != null) {
            if (!chunkLoaded(device.position)) return null;
            TileState tile = tile(device.position.getBlock());
            if (tile == null) return null;
            var data = tile.getPersistentDataContainer();
            return hasId(data, device.id) ? new Stored(data, tile::update) : null;
        }
        ItemStack stack = player.getInventory().getItem(device.hand);
        if (items.kind(stack) != device.kind) return null;
        var meta = stack.getItemMeta();
        var data = meta.getPersistentDataContainer();
        return hasId(data, device.id) ? new Stored(data, () -> {
            stack.setItemMeta(meta);
            player.getInventory().setItem(device.hand, stack);
        }) : null;
    }

    private boolean hasId(PersistentDataContainer data, UUID id) {
        return id.toString().equals(data.get(items.id, PersistentDataType.STRING));
    }

    private static boolean chunkLoaded(Location location) {
        return location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }

    private boolean enabled(PersistentDataContainer data) {
        return data.has(items.antenna, PersistentDataType.BYTE);
    }

    private List<String> tracks(PersistentDataContainer data) {
        String stored = data.getOrDefault(items.media, PersistentDataType.STRING, "");
        return stored.isEmpty() ? new ArrayList<>() : new ArrayList<>(List.of(stored.split(",")));
    }

    private ItemStack fromData(PersistentDataContainer data) {
        ItemStack result = items.create(items.kind(data));
        var meta = result.getItemMeta();
        var portable = meta.getPersistentDataContainer();
        data.copyTo(portable, true);
        portable.remove(items.part);
        portable.remove(items.rotation);
        result.setItemMeta(meta);
        return result;
    }

    private boolean finishRecording(Player player, UUID recording) {
        int slot = find(player, Kind.BLANK);
        if (!replace(player, slot, items.create(Kind.DISC, recording.toString()))) return false;
        player.sendMessage("Запись завершена. Вставь пластинку в бумбокс или проигрыватель.");
        return true;
    }

    private boolean replace(Player player, int slot, ItemStack result) {
        if (slot < 0) return false;
        var inventory = player.getInventory();
        if (inventory.getItem(slot).getAmount() == 1) {
            inventory.setItem(slot, result);
        } else {
            int free = inventory.firstEmpty();
            if (free < 0) return false;
            consume(player, slot);
            inventory.setItem(free, result);
        }
        return true;
    }

    private void consume(Player player, int slot) {
        ItemStack stack = player.getInventory().getItem(slot);
        if (stack.getAmount() == 1) player.getInventory().clear(slot);
        else stack.setAmount(stack.getAmount() - 1);
    }

    private int find(Player player, Kind type) {
        ItemStack[] slots = player.getInventory().getStorageContents();
        for (int i = 0; i < slots.length; i++) {
            if (items.kind(slots[i]) == type) return i;
        }
        return -1;
    }

    private int findMaterial(Player player, Material material) {
        ItemStack[] slots = player.getInventory().getStorageContents();
        for (int i = 0; i < slots.length; i++) {
            if (slots[i] != null && slots[i].getType() == material && items.kind(slots[i]) == null) return i;
        }
        return -1;
    }

    private static ItemStack named(Material material, String name) {
        var item = new ItemStack(material);
        var meta = item.getItemMeta();
        meta.setDisplayName(name);
        item.setItemMeta(meta);
        return item;
    }

    private record Device(Kind kind, UUID id, Location position, EquipmentSlot hand) {}
    private record Stored(PersistentDataContainer data, Runnable save) {}

    private static final class DeviceMenu implements InventoryHolder {
        final Device device;
        final boolean originalPanel;
        final UUID token = UUID.randomUUID();
        Inventory inventory;

        DeviceMenu(Device device, boolean originalPanel) {
            this.device = device;
            this.originalPanel = originalPanel;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
