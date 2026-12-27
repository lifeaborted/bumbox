package com.customdiscs.item;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.AlbumEntry;
import net.minecraft.core.HolderLookup;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * Крафт 4 одинаковых обложек одинакового размера S×S в одну большую (2S)×(2S).
 * Альтернатива автоматическому объединению квадратом на стене/полу/потолке.
 */
public class PosterRecipe extends CustomRecipe {
    public PosterRecipe(CraftingBookCategory category) {
        super(category);
    }

    private ItemStack find(CraftingInput input) {
        ItemStack first = ItemStack.EMPTY;
        int firstSize = 0;
        int count = 0;
        for (ItemStack stack : input.items()) {
            if (stack.isEmpty()) continue;
            if (!stack.is(CustomDiscsMod.ALBUM_COVER) || !stack.has(CustomDiscsMod.COVER_IMAGE)) {
                return ItemStack.EMPTY;
            }
            // Запрещаем сливать наполненные альбомы, чтобы не потерять пластинки
            List<AlbumEntry> album = stack.get(CustomDiscsMod.ALBUM_DISCS);
            if (album != null && !album.isEmpty()) {
                return ItemStack.EMPTY;
            }
            int size = stack.getOrDefault(CustomDiscsMod.COVER_SIZE, 1);
            if (size * 2 > WallCover.MAX_POSTER_SIZE) {
                return ItemStack.EMPTY;
            }
            if (first.isEmpty()) {
                first = stack;
                firstSize = size;
            } else {
                if (size != firstSize) return ItemStack.EMPTY;
                if (!ItemStack.isSameItemSameComponents(first, stack)) return ItemStack.EMPTY;
            }
            count++;
        }
        return count == 4 ? first : ItemStack.EMPTY;
    }

    @Override
    public boolean matches(CraftingInput input, Level level) {
        return !find(input).isEmpty();
    }

    @Override
    public boolean canCraftInDimensions(int w, int h) {
        return w * h >= 4;
    }

    @Override
    public ItemStack assemble(CraftingInput input, HolderLookup.Provider provider) {
        ItemStack base = find(input);
        if (base.isEmpty()) return ItemStack.EMPTY;
        int nextSize = base.getOrDefault(CustomDiscsMod.COVER_SIZE, 1) * 2;
        ItemStack result = base.copyWithCount(1);
        result.set(CustomDiscsMod.COVER_SIZE, nextSize);
        return result;
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return CustomDiscsMod.POSTER_RECIPE;
    }
}
