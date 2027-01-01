// src/main/java/com/customdiscs/block/DiscRecorderMenu.java
package com.customdiscs.block;

import com.customdiscs.item.BukkitMedia;
import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.item.CoverPrint;
import com.customdiscs.item.RecordedDiscItem;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;

public class DiscRecorderMenu extends AbstractContainerMenu {
    public static final int GUI_WIDTH = 210;
    public static final int GUI_HEIGHT = 194;
    public static final int DISC_SLOT = 0;
    public static final int PAPER_SLOT = 1;
    public static final int INV_START = 2;
    public static final int INV_X = 24;
    public static final int INV_Y = 108;
    public static final int HOTBAR_Y = 166;

    private final Container recorderSlots = new SimpleContainer(2);

    public DiscRecorderMenu(int syncId, Inventory playerInv) {
        super(CustomDiscsMod.DISC_RECORDER_MENU, syncId);

        addSlot(new Slot(recorderSlots, DISC_SLOT, 10, 20) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return stack.is(CustomDiscsMod.BLANK_DISC) || stack.is(CustomDiscsMod.RECORDED_DISC)
                    || BukkitMedia.isKind(stack, "BLANK")
                    || BukkitMedia.isKind(stack, "DISC");
            }
            @Override
            public int getMaxStackSize() { return 1; }
        });

        addSlot(new Slot(recorderSlots, PAPER_SLOT, 10, 42) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return stack.is(Items.PAPER);
            }
            @Override
            public int getMaxStackSize() { return 64; }
        });

        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                addSlot(new Slot(playerInv, col + row * 9 + 9,
                    INV_X + col * 18, INV_Y + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) {
            addSlot(new Slot(playerInv, col, INV_X + col * 18, HOTBAR_Y));
        }
    }

    public boolean hasBlankOrRecordedDisc() {
        return !recorderSlots.getItem(DISC_SLOT).isEmpty();
    }

    public boolean hasPaper() {
        ItemStack paper = recorderSlots.getItem(PAPER_SLOT);
        return paper.is(Items.PAPER) && !paper.isEmpty();
    }

    public int discTrackCount() {
        return com.customdiscs.menu.BoomboxMenu.tracksOf(recorderSlots.getItem(DISC_SLOT)).size();
    }

    public boolean writeTrackToSlot(DiscTrackData data) {
        return writeTrackToSlot(data, false);
    }

    public boolean writeTrackToSlot(DiscTrackData data, boolean append) {
        if (!hasBlankOrRecordedDisc() || data == null) return false;
        ItemStack existing = recorderSlots.getItem(DISC_SLOT);
        List<DiscTrackData> nextTracks;
        if (append && existing.is(CustomDiscsMod.RECORDED_DISC)) {
            List<DiscTrackData> current = RecordedDiscItem.getTracks(existing);
            if (current.size() >= CustomDiscsMod.MAX_DISC_PLAYLIST_SIZE) {
                return false;
            }
            nextTracks = new ArrayList<>(current);
            nextTracks.add(data);
        } else {
            nextTracks = List.of(data);
        }
        recorderSlots.setItem(DISC_SLOT, RecordedDiscItem.fromTracks(nextTracks));
        broadcastChanges();
        return true;
    }

    public DiscTrackData recordedDiscData() {
        ItemStack stack = recorderSlots.getItem(DISC_SLOT);
        if (!stack.is(CustomDiscsMod.RECORDED_DISC)) {
            var tracks = BukkitMedia.tracks(stack);
            return tracks.isEmpty() ? null : tracks.getFirst();
        }
        return stack.get(CustomDiscsMod.DISC_TRACK_DATA);
    }

    public boolean clearDiscToBlank() {
        if (recordedDiscData() == null) return false;
        recorderSlots.setItem(DISC_SLOT, new ItemStack(CustomDiscsMod.BLANK_DISC));
        broadcastChanges();
        return true;
    }

    /** Печатает обложку текущей пластинки, тратя 1 лист бумаги из слота PAPER_SLOT. */
    public boolean printCover(Player player) {
        DiscTrackData data = recordedDiscData();
        if (data == null) return false;
        ItemStack paper = recorderSlots.getItem(PAPER_SLOT);
        if (!paper.is(Items.PAPER) || paper.isEmpty()) return false;

        ItemStack cover = CoverPrint.createCoverItem(data);
        if (cover.isEmpty()) return false;

        if (!player.getAbilities().instabuild) {
            paper.shrink(1);
            recorderSlots.setChanged();
        }
        if (!player.getInventory().add(cover)) {
            player.drop(cover, false);
        }
        player.level().playSound(null, player.blockPosition(),
            SoundEvents.UI_CARTOGRAPHY_TABLE_TAKE_RESULT, SoundSource.PLAYERS, 0.8f, 1.0f);
        broadcastChanges();
        return true;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int idx) {
        Slot slot = slots.get(idx);
        if (!slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        ItemStack copy = stack.copy();

        if (idx == DISC_SLOT || idx == PAPER_SLOT) {
            if (!moveItemStackTo(stack, INV_START, slots.size(), true)) return ItemStack.EMPTY;
        } else if (stack.is(Items.PAPER)) {
            if (!moveItemStackTo(stack, PAPER_SLOT, PAPER_SLOT + 1, false)) return ItemStack.EMPTY;
        } else if (stack.is(CustomDiscsMod.BLANK_DISC) || stack.is(CustomDiscsMod.RECORDED_DISC)) {
            if (!moveItemStackTo(stack, DISC_SLOT, DISC_SLOT + 1, false)) return ItemStack.EMPTY;
        } else {
            return ItemStack.EMPTY;
        }

        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
        else slot.setChanged();
        return copy;
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        clearContainer(player, recorderSlots);
    }

    @Override
    public boolean stillValid(Player player) {
        return true;
    }
}
