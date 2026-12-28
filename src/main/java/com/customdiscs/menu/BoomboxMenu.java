package com.customdiscs.menu;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.item.AlbumCoverItem;
import com.customdiscs.item.RecordedDiscItem;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;

import java.util.List;

/**
 * Меню бумбокса: один слот под записанную пластинку (одиночную или
 * многотрековую) либо под альбом с пластинками, плюс инвентарь игрока.
 * Точный предмет хранится в DataComponents.CONTAINER, а плоский список треков
 * дублируется в BOOMBOX_TRACK / BOOMBOX_PLAYLIST для рендера и фонового звука.
 */
public final class BoomboxMenu extends AbstractContainerMenu {
    public static final int GUI_WIDTH = 360;
    public static final int GUI_HEIGHT = 250;
    public static final int DISC_SLOT = 0;
    public static final int INV_START = 1;
    public static final int HOTBAR_START = 28;
    public static final int INV_X = 99;
    public static final int INV_Y = 164;
    public static final int HOTBAR_Y = 226;
    public static final int DISC_X = 11;
    public static final int DISC_Y = 20;

    private final Player owner;
    private final String boomboxId;
    private ItemStack sourceStack;
    private final Container discContainer;
    private final ContainerData syncData;

    /** Конструктор, который вызывает MenuType на клиенте и сервере. */
    public BoomboxMenu(int syncId, Inventory playerInventory) {
        this(syncId, playerInventory, ItemStack.EMPTY);
    }

    /** Серверная сторона передаёт сюда реальный ItemStack из руки игрока. */
    public BoomboxMenu(int syncId, Inventory playerInventory, ItemStack sourceStack) {
        super(CustomDiscsMod.BOOMBOX_MENU, syncId);
        this.owner = playerInventory.player;
        this.sourceStack = sourceStack == null ? ItemStack.EMPTY : sourceStack;
        String id = this.sourceStack.get(CustomDiscsMod.BOOMBOX_ID);
        this.boomboxId = id == null ? "" : id;
        this.syncData = new SimpleContainerData(1);
        this.syncData.set(0, Boolean.TRUE.equals(this.sourceStack.get(CustomDiscsMod.HAS_ANTENNA)) ? 1 : 0);
        addDataSlots(this.syncData);

        this.discContainer = new SimpleContainer(1) {
            @Override
            public void setChanged() {
                super.setChanged();
                persistToBoombox();
            }
        };

        ItemContainerContents saved = this.sourceStack.get(DataComponents.CONTAINER);
        if (saved != null) {
            ItemStack restored = saved.copyOne();
            if (isPlayableItem(restored)) {
                this.discContainer.setItem(0, restored);
            }
        }
        if (this.discContainer.getItem(0).isEmpty()) {
            List<DiscTrackData> storedPlaylist = this.sourceStack.get(CustomDiscsMod.BOOMBOX_PLAYLIST);
            if (storedPlaylist != null && !storedPlaylist.isEmpty()) {
                this.discContainer.setItem(0, RecordedDiscItem.fromTracks(storedPlaylist));
            } else {
                DiscTrackData stored = this.sourceStack.get(CustomDiscsMod.BOOMBOX_TRACK);
                if (stored != null) {
                    this.discContainer.setItem(0, recordedDisc(stored));
                }
            }
        }

        addSlot(new Slot(discContainer, 0, DISC_X, DISC_Y) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return isPlayableItem(stack);
            }

            @Override
            public int getMaxStackSize() {
                return 1;
            }
        });

        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                addSlot(new Slot(playerInventory, col + row * 9 + 9,
                    INV_X + col * 18, INV_Y + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) {
            addSlot(new Slot(playerInventory, col, INV_X + col * 18, HOTBAR_Y));
        }
    }

    public static boolean isPlayableItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (stack.is(CustomDiscsMod.RECORDED_DISC)) {
            return !RecordedDiscItem.getTracks(stack).isEmpty();
        }
        if (stack.is(CustomDiscsMod.ALBUM_COVER)) {
            return AlbumCoverItem.hasDiscs(stack);
        }
        return false;
    }

    public static List<DiscTrackData> tracksOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return List.of();
        if (stack.is(CustomDiscsMod.RECORDED_DISC)) {
            return RecordedDiscItem.getTracks(stack);
        }
        if (stack.is(CustomDiscsMod.ALBUM_COVER)) {
            return AlbumCoverItem.getAllTracks(stack);
        }
        return List.of();
    }

    public static ItemStack recordedDisc(DiscTrackData data) {
        return RecordedDiscItem.fromTracks(List.of(data));
    }

    public String boomboxId() {
        return boomboxId;
    }

    public boolean hasAntenna() {
        return syncData.get(0) != 0;
    }

    /** Все треки текущей пластинки или альбома в слоте (пустой список — слот пуст). */
    public List<DiscTrackData> playlist() {
        return tracksOf(discContainer.getItem(0));
    }

    /** Первый трек текущей пластинки/альбома в слоте (null — слот пуст). */
    public DiscTrackData discData() {
        List<DiscTrackData> tracks = playlist();
        return tracks.isEmpty() ? null : tracks.get(0);
    }

    public boolean hasDisc() {
        return !playlist().isEmpty();
    }

    private void persistToBoombox() {
        if (owner == null || owner.level() == null || owner.level().isClientSide || boomboxId.isEmpty()) {
            return;
        }
        ItemStack current = findCurrentStack();
        if (current.isEmpty()) return;

        ItemStack slotItem = discContainer.getItem(0);
        List<DiscTrackData> tracks = tracksOf(slotItem);
        if (slotItem.isEmpty() || tracks.isEmpty()) {
            current.remove(DataComponents.CONTAINER);
            current.remove(CustomDiscsMod.BOOMBOX_TRACK);
            current.remove(CustomDiscsMod.BOOMBOX_PLAYLIST);
        } else {
            current.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(slotItem.copyWithCount(1))));
            current.set(CustomDiscsMod.BOOMBOX_TRACK, tracks.get(0));
            if (tracks.size() > 1) {
                int cap = Math.min(tracks.size(), CustomDiscsMod.MAX_DISC_PLAYLIST_SIZE);
                current.set(CustomDiscsMod.BOOMBOX_PLAYLIST, List.copyOf(tracks.subList(0, cap)));
            } else {
                current.remove(CustomDiscsMod.BOOMBOX_PLAYLIST);
            }
        }
        owner.getInventory().setChanged();
    }

    private ItemStack findCurrentStack() {
        if (!sourceStack.isEmpty() && sourceStack.is(CustomDiscsMod.BOOMBOX)
            && boomboxId.equals(sourceStack.get(CustomDiscsMod.BOOMBOX_ID))) {
            return sourceStack;
        }
        if (owner == null) return ItemStack.EMPTY;
        if (isSameBoombox(owner.containerMenu.getCarried())) {
            return owner.containerMenu.getCarried();
        }
        for (ItemStack candidate : owner.getInventory().items) {
            if (isSameBoombox(candidate)) return candidate;
        }
        for (ItemStack candidate : owner.getInventory().offhand) {
            if (isSameBoombox(candidate)) return candidate;
        }
        for (ItemStack candidate : owner.getInventory().armor) {
            if (isSameBoombox(candidate)) return candidate;
        }
        return ItemStack.EMPTY;
    }

    private boolean isSameBoombox(ItemStack candidate) {
        return candidate.is(CustomDiscsMod.BOOMBOX)
            && boomboxId.equals(candidate.get(CustomDiscsMod.BOOMBOX_ID));
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        Slot slot = slots.get(index);
        if (!slot.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = slot.getItem();
        ItemStack copy = stack.copy();

        if (index == DISC_SLOT) {
            if (!moveItemStackTo(stack, INV_START, slots.size(), true)) return ItemStack.EMPTY;
        } else {
            if (!isPlayableItem(stack)
                || !moveItemStackTo(stack, DISC_SLOT, DISC_SLOT + 1, false)) {
                return ItemStack.EMPTY;
            }
        }
        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
        else slot.setChanged();
        return copy;
    }

    @Override
    public void removed(Player player) {
        persistToBoombox();
        super.removed(player);
    }

    @Override
    public boolean stillValid(Player player) {
        if (owner == null || !owner.isAlive()) return false;
        if (owner.level() == null) return false;
        if (owner.level().isClientSide) return true;
        return !boomboxId.isEmpty() && !findCurrentStack().isEmpty();
    }
}
