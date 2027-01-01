package com.customdiscs.item;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.network.DiscNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;

public final class BukkitCreativeItems {
    public enum Mode { FABRIC, BUKKIT, VANILLA }

    private BukkitCreativeItems() {}

    public static CompoundTag tags(ItemStack stack) {
        return BukkitMedia.tags(stack);
    }

    public static boolean isBoombox(ItemStack stack) {
        return stack.is(CustomDiscsMod.BOOMBOX) || (stack.is(Items.JUKEBOX) &&
            tags(stack).getString("customdiscs:kind").equals("BOOMBOX"));
    }

    public static Mode mode() {
        var client = Minecraft.getInstance();
        if (client == null || client.getConnection() == null || client.hasSingleplayerServer()
            || ClientPlayNetworking.canSend(DiscNetworking.FinishRecordC2S.TYPE)) {
            return Mode.FABRIC;
        }
        return ClientPlayNetworking.canSend(CustomDiscsMod.id("bukkit_radio_v1")) ? Mode.BUKKIT : Mode.VANILLA;
    }

    public static void register() {
        ItemGroupEvents.modifyEntriesEvent(CreativeModeTabs.REDSTONE_BLOCKS).register(entries -> {
            Mode mode = mode();
            if (mode == Mode.VANILLA) return;
            for (Item item : new Item[]{CustomDiscsMod.DISC_RECORDER_ITEM, CustomDiscsMod.BOOMBOX,
                CustomDiscsMod.RECORD_PLAYER_ITEM, CustomDiscsMod.RADIO_ANTENNA}) {
                var stack = new ItemStack(item);
                entries.accept(mode == Mode.BUKKIT ? carrier(stack) : stack);
            }
        });
        ItemGroupEvents.modifyEntriesEvent(CreativeModeTabs.TOOLS_AND_UTILITIES).register(entries -> {
            Mode mode = mode();
            if (mode == Mode.VANILLA) return;
            var blank = new ItemStack(CustomDiscsMod.BLANK_DISC);
            entries.addAfter(new ItemStack(Items.MUSIC_DISC_PIGSTEP), mode == Mode.BUKKIT ? carrier(blank) : blank);
        });
    }

    public static ItemStack carrier(ItemStack stack) {
        if (stack.is(CustomDiscsMod.BOOMBOX)) return template(stack, Items.JUKEBOX, "BOOMBOX", 1, "Бумбокс");
        if (stack.is(CustomDiscsMod.RECORD_PLAYER_ITEM)) {
            return template(stack, Items.JUKEBOX, "PLAYER", 1, "Проигрыватель Custom Discs");
        }
        if (stack.is(CustomDiscsMod.DISC_RECORDER_ITEM)) return template(stack, Items.BARREL, "RECORDER", 1, "Станок записи пластинок");
        if (stack.is(CustomDiscsMod.RADIO_ANTENNA)) return template(stack, Items.LIGHTNING_ROD, "ANTENNA", 64, "Антенна связи");
        if (stack.is(CustomDiscsMod.BLANK_DISC)) return template(stack, Items.MUSIC_DISC_13, "BLANK", 16, "Чистая пластинка");
        return stack;
    }

    private static ItemStack template(ItemStack source, Item base, String kind, int limit, String name) {
        ItemStack stack = new ItemStack(base, Math.min(source.getCount(), limit));
        if (limit != base.getDefaultMaxStackSize()) stack.set(DataComponents.MAX_STACK_SIZE, limit);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(name));
        var values = new CompoundTag();
        values.putString("customdiscs:kind", kind);
        if (Boolean.TRUE.equals(source.get(CustomDiscsMod.HAS_ANTENNA))) values.putByte("customdiscs:antenna", (byte) 1);
        var tag = new CompoundTag();
        tag.put("PublicBukkitValues", values);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return stack;
    }
}
