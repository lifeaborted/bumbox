package com.customdiscs.bukkit;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.UUID;

final class DeviceItems {
    enum Kind {
        BLANK(Material.MUSIC_DISC_13, "Чистая пластинка"),
        DISC(Material.MUSIC_DISC_CAT, "Записанная пластинка"),
        BOOMBOX(Material.JUKEBOX, "Бумбокс"),
        PLAYER(Material.JUKEBOX, "Проигрыватель Custom Discs"),
        RECORDER(Material.BARREL, "Станок записи пластинок"),
        ANTENNA(Material.LIGHTNING_ROD, "Антенна связи"),
        ALBUM(Material.PAPER, "Обложка альбома"),
        POSTER(Material.ITEM_FRAME, "Постер");

        final Material material;
        final String title;

        Kind(Material material, String title) {
            this.material = material;
            this.title = title;
        }

        boolean device() {
            return this == BOOMBOX || this == PLAYER || this == RECORDER;
        }
    }

    final NamespacedKey kind;
    final NamespacedKey id;
    final NamespacedKey media;
    final NamespacedKey antenna;
    final NamespacedKey trackIndex;
    final NamespacedKey containsAlbum;
    final NamespacedKey rotation;
    final NamespacedKey part;
    final NamespacedKey worldModel;
    final NamespacedKey shuffle;
    final NamespacedKey repeat;
    private final CustomDiscsPlugin plugin;

    DeviceItems(CustomDiscsPlugin plugin) {
        this.plugin = plugin;
        kind = new NamespacedKey(plugin, "kind");
        id = new NamespacedKey(plugin, "device");
        media = new NamespacedKey(plugin, "recordings");
        antenna = new NamespacedKey(plugin, "antenna");
        trackIndex = new NamespacedKey(plugin, "track_index");
        containsAlbum = new NamespacedKey(plugin, "contains_album");
        rotation = new NamespacedKey(plugin, "rotation");
        part = new NamespacedKey(plugin, "station_part");
        worldModel = new NamespacedKey(plugin, "world_model");
        shuffle = new NamespacedKey(plugin, "shuffle");
        repeat = new NamespacedKey(plugin, "repeat");
    }

    ItemStack create(Kind type) {
        return create(type, null);
    }

    ItemStack create(Kind type, String tracks) {
        var stack = new ItemStack(type.material);
        var meta = stack.getItemMeta();
        meta.setDisplayName(type.title);
        if (type == Kind.BLANK) meta.setMaxStackSize(16);
        else if (type != Kind.ANTENNA) meta.setMaxStackSize(1);
        var data = meta.getPersistentDataContainer();
        data.set(kind, PersistentDataType.STRING, type.name());
        if (tracks != null) data.set(media, PersistentDataType.STRING, tracks);
        stack.setItemMeta(meta);
        return stack;
    }

    Kind kind(ItemStack stack) {
        return stack == null || !stack.hasItemMeta() ? null : kind(stack.getItemMeta().getPersistentDataContainer());
    }

    Kind kind(PersistentDataContainer data) {
        String value = data.get(kind, PersistentDataType.STRING);
        if (value == null) return null;
        try {
            return Kind.valueOf(value);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    PersistentDataContainer data(ItemStack stack) {
        return stack.getItemMeta().getPersistentDataContainer();
    }

    String tracks(ItemStack stack) {
        return data(stack).getOrDefault(media, PersistentDataType.STRING, "");
    }

    UUID ensureId(PersistentDataContainer data) {
        String existing = data.get(id, PersistentDataType.STRING);
        if (existing != null) return UUID.fromString(existing);
        UUID created = UUID.randomUUID();
        data.set(id, PersistentDataType.STRING, created.toString());
        return created;
    }

    void registerRecipes() {
        var blank = create(Kind.BLANK);
        blank.setAmount(2);
        add(register("blank_disc", blank, " C ", "CNC", " C ")
            .setIngredient('C', Material.COAL).setIngredient('N', Material.IRON_NUGGET));
        add(register("boombox", create(Kind.BOOMBOX), "IRI", "NJN", "IRI")
            .setIngredient('I', Material.IRON_INGOT).setIngredient('R', Material.REDSTONE)
            .setIngredient('N', Material.NOTE_BLOCK).setIngredient('J', Material.JUKEBOX));
        add(register("record_player", create(Kind.PLAYER), " P ", "PJP", "BRB")
            .setIngredient('P', new RecipeChoice.MaterialChoice(Tag.PLANKS))
            .setIngredient('J', Material.JUKEBOX).setIngredient('B', Material.IRON_INGOT)
            .setIngredient('R', Material.REDSTONE));
        add(register("disc_recorder", create(Kind.RECORDER), "PIP", "RNR", "PDP")
            .setIngredient('P', new RecipeChoice.MaterialChoice(Tag.PLANKS))
            .setIngredient('I', Material.IRON_INGOT).setIngredient('R', Material.REDSTONE)
            .setIngredient('N', Material.NOTE_BLOCK).setIngredient('D', Material.DIAMOND));
        add(register("radio_antenna", create(Kind.ANTENNA), " A ", " L ", "IRI")
            .setIngredient('A', Material.AMETHYST_SHARD).setIngredient('L', Material.LIGHTNING_ROD)
            .setIngredient('I', Material.IRON_INGOT).setIngredient('R', Material.REDSTONE));
        plugin.getServer().addRecipe(new ShapelessRecipe(new NamespacedKey(plugin, "antenna_upgrade"), create(Kind.BOOMBOX))
            .addIngredient(Material.JUKEBOX).addIngredient(Material.LIGHTNING_ROD));
        add(register("album_poster", create(Kind.POSTER), "AA", "AA").setIngredient('A', Material.PAPER));
    }

    private ShapedRecipe register(String name, ItemStack result, String... rows) {
        return new ShapedRecipe(new NamespacedKey(plugin, name), result).shape(rows);
    }

    private void add(ShapedRecipe recipe) {
        plugin.getServer().addRecipe(recipe);
    }
}
