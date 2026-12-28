package com.customdiscs.item;

import com.customdiscs.CustomDiscsMod;
import net.minecraft.core.HolderLookup;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.Level;

/**
 * Бесформенный крафт апгрейда сетевой антенной:
 * Бумбокс + Антенна связи -> Бумбокс (с сетевым стримингом)
 * Проигрыватель + Антенна связи -> Проигрыватель (с сетевым стримингом)
 * Все существующие компоненты (пластинка, альбом, ID) сохраняются.
 */
public final class AntennaUpgradeRecipe extends CustomRecipe {
    public AntennaUpgradeRecipe(CraftingBookCategory category) {
        super(category);
    }

    private ItemStack findDevice(CraftingInput input) {
        ItemStack device = ItemStack.EMPTY;
        int antennas = 0;
        for (ItemStack stack : input.items()) {
            if (stack.isEmpty()) continue;
            if (stack.is(CustomDiscsMod.RADIO_ANTENNA)) {
                antennas++;
                if (antennas > 1) return ItemStack.EMPTY;
            } else if (stack.is(CustomDiscsMod.BOOMBOX) || stack.is(CustomDiscsMod.RECORD_PLAYER_ITEM)) {
                if (!device.isEmpty()) return ItemStack.EMPTY;
                if (Boolean.TRUE.equals(stack.get(CustomDiscsMod.HAS_ANTENNA))) return ItemStack.EMPTY;
                device = stack;
            } else {
                return ItemStack.EMPTY;
            }
        }
        return (!device.isEmpty() && antennas == 1) ? device : ItemStack.EMPTY;
    }

    @Override
    public boolean matches(CraftingInput input, Level level) {
        return !findDevice(input).isEmpty();
    }

    @Override
    public boolean canCraftInDimensions(int width, int height) {
        return width * height >= 2;
    }

    @Override
    public ItemStack assemble(CraftingInput input, HolderLookup.Provider registries) {
        ItemStack device = findDevice(input);
        if (device.isEmpty()) return ItemStack.EMPTY;
        ItemStack upgraded = device.copyWithCount(1);
        upgraded.set(CustomDiscsMod.HAS_ANTENNA, true);
        return upgraded;
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return CustomDiscsMod.ANTENNA_UPGRADE_RECIPE;
    }
}
