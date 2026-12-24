// src/main/java/com/customdiscs/block/DiscRecorderMenu.java
package com.customdiscs.block;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscTrackData;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

public class DiscRecorderMenu extends AbstractContainerMenu {
    private final Container discSlot = new SimpleContainer(1);

    public DiscRecorderMenu(int syncId, Inventory playerInv) {
        super(CustomDiscsMod.DISC_RECORDER_MENU, syncId);

        addSlot(new Slot(discSlot, 0, 9, 20) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return stack.is(CustomDiscsMod.BLANK_DISC) || stack.is(CustomDiscsMod.RECORDED_DISC);
            }
            @Override
            public int getMaxStackSize() { return 1; }
        });

        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                addSlot(new Slot(playerInv, col + row * 9 + 9, 8 + col * 18, 84 + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) {
            addSlot(new Slot(playerInv, col, 8 + col * 18, 142));
        }
    }

    public boolean hasBlankOrRecordedDisc() {
        return !discSlot.getItem(0).isEmpty();
    }

    public boolean writeTrackToSlot(DiscTrackData data) {
        if (!hasBlankOrRecordedDisc()) return false;
        ItemStack recorded = new ItemStack(CustomDiscsMod.RECORDED_DISC);
        recorded.set(CustomDiscsMod.DISC_TRACK_DATA, data);
        discSlot.setItem(0, recorded);
        broadcastChanges();
        return true;
    }

    public DiscTrackData recordedDiscData() {
        ItemStack stack = discSlot.getItem(0);
        if (!stack.is(CustomDiscsMod.RECORDED_DISC)) return null;
        return stack.get(CustomDiscsMod.DISC_TRACK_DATA);
    }

    public boolean clearDiscToBlank() {
        if (recordedDiscData() == null) return false;
        discSlot.setItem(0, new ItemStack(CustomDiscsMod.BLANK_DISC));
        broadcastChanges();
        return true;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int idx) {
        Slot slot = slots.get(idx);
        if (!slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        ItemStack copy = stack.copy();

        if (idx == 0) {
            if (!moveItemStackTo(stack, 1, slots.size(), true)) return ItemStack.EMPTY;
        } else {
            if (!moveItemStackTo(stack, 0, 1, false)) return ItemStack.EMPTY;
        }
        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
        else slot.setChanged();
        return copy;
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        clearContainer(player, discSlot);
    }

    @Override
    public boolean stillValid(Player player) {
        return true;
    }
}
