package com.customdiscs.item;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.audio.CoverArt;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.Base64;

public final class CoverPrint extends CustomRecipe {
    public CoverPrint(CraftingBookCategory category) { super(category); }

    private static DiscTrackData track(CraftingInput input) {
        DiscTrackData track = null;
        boolean paper = false, dye = false;
        for (ItemStack stack : input.items()) {
            if (stack.isEmpty()) continue;
            if (stack.is(Items.PAPER) && !paper) paper = true;
            else if (stack.is(Items.BLACK_DYE) && !dye) dye = true;
            else if (stack.is(CustomDiscsMod.RECORDED_DISC) && track == null) {
                track = stack.get(CustomDiscsMod.DISC_TRACK_DATA);
                if (track == null) return null;
            } else return null;
        }
        return paper && dye ? track : null;
    }

    @Override public boolean matches(CraftingInput input, Level level) { return track(input) != null; }
    @Override public boolean canCraftInDimensions(int w, int h) { return w*h >= 3; }
    @Override public RecipeSerializer<?> getSerializer() { return CustomDiscsMod.COVER_RECIPE; }

    @Override public NonNullList<ItemStack> getRemainingItems(CraftingInput input) {
        var result = NonNullList.withSize(input.size(), ItemStack.EMPTY);
        for (int i=0; i<input.size(); i++) {
            var stack = input.getItem(i);
            if (stack.is(CustomDiscsMod.RECORDED_DISC)) result.set(i, stack.copyWithCount(1));
        }
        return result;
    }

    @Override public ItemStack assemble(CraftingInput input, HolderLookup.Provider lookups) {
        var data = track(input);
        if (data == null) return ItemStack.EMPTY;
        var cover = new ItemStack(CustomDiscsMod.ALBUM_COVER);
        cover.set(DataComponents.ITEM_NAME, Component.translatable("customdiscs.cover.name",data.displayName()));
        byte[] rgb = readArt(data.sha256());
        String art = rgb == null ? "#" + Integer.toHexString(data.labelColor() & 0xffffff)
                                 : Base64.getEncoder().encodeToString(rgb);
        cover.set(CustomDiscsMod.COVER_IMAGE, art);
        if (rgb != null && data.sha256() != null && !data.sha256().isBlank()) {
            cover.set(CustomDiscsMod.COVER_HASH, data.sha256());
        }
        return cover;
    }

    private static byte[] readArt(String hash) {
        var cache = DiscCacheManager.serverCache();
        if (cache == null) return null;
        var path = cache.touchAndGet(hash);
        if (path.isEmpty()) return null;
        try (var file = new RandomAccessFile(path.get().toFile(),"r")) {
            return CoverArt.readFooter(file);
        } catch (IOException ignored) { return null; }
    }
}
