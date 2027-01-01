package com.customdiscs.item;

import com.customdiscs.data.DiscTrackData;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

import java.util.ArrayList;
import java.util.List;

public final class BukkitMedia {
    private BukkitMedia() {}

    public static CompoundTag tags(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data == null ? new CompoundTag() : data.copyTag().getCompound("PublicBukkitValues");
    }

    public static boolean isKind(ItemStack stack, String kind) {
        return tags(stack).getString("customdiscs:kind").equals(kind);
    }

    public static List<DiscTrackData> tracks(ItemStack stack) {
        return tracks(tags(stack));
    }

    public static List<DiscTrackData> tracks(CompoundTag data) {
        String recordings = data.getString("customdiscs:recordings");
        if (recordings.isBlank()) return List.of();
        String[] ids = recordings.split(",");
        String[] titles = data.getString("customdiscs:titles").split("\n", -1);
        int[] durations = data.getIntArray("customdiscs:durations");
        var result = new ArrayList<DiscTrackData>(ids.length);
        for (int i = 0; i < ids.length; i++) {
            String title = i < titles.length && !titles[i].isBlank() ? titles[i] : "Запись " + (i + 1);
            result.add(new DiscTrackData("bukkit:" + ids[i], "", "local", "", title,
                i < durations.length ? durations[i] : 0, 0xD4D4D4));
        }
        return result;
    }

}
