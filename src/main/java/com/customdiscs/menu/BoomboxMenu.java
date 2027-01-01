package com.customdiscs.menu;

import com.customdiscs.item.BukkitMedia;
import com.customdiscs.CustomDiscsMod;
import com.customdiscs.block.BoomboxBlockEntity;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.item.AlbumCoverItem;
import com.customdiscs.item.RecordedDiscItem;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;

import java.util.List;

/**
 * Меню бумбокса: слот под пластинку/альбом (DISC_SLOT) и съёмный слот под
 * Антенну связи (ANTENNA_SLOT), плюс инвентарь игрока.
 */
public final class BoomboxMenu extends AbstractContainerMenu {
    public static final int GUI_WIDTH = 230;
    public static final int GUI_HEIGHT = 286;
    public static final int DISC_SLOT = 0;
    public static final int ANTENNA_SLOT = 1;
    public static final int INV_START = 2;
    public static final int HOTBAR_START = 29;
    public static final int INV_X = 34;
    public static final int INV_Y = 198;
    public static final int HOTBAR_Y = 260;
    public static final int DISC_X = 11;
    public static final int DISC_Y = 19;
    public static final int ANTENNA_X = 11;
    public static final int ANTENNA_Y = 39;

    private final Player owner;
    private final String boomboxId;
    private final ItemStack sourceStack;
    private final BoomboxBlockEntity block;
    private final SimpleContainer container;

    /** Клиент получает ID открытого бумбокса, а содержимое слотов синхронизирует сервер. */
    public BoomboxMenu(int syncId, Inventory playerInventory, String boomboxId) {
        this(syncId, playerInventory, ItemStack.EMPTY, boomboxId, null);
    }

    /** Серверная сторона передаёт сюда реальный ItemStack из руки игрока. */
    public BoomboxMenu(int syncId, Inventory playerInventory, ItemStack sourceStack) {
        this(syncId, playerInventory, sourceStack, sourceStack.getOrDefault(CustomDiscsMod.BOOMBOX_ID, ""), null);
    }

    public BoomboxMenu(int syncId, Inventory playerInventory, BoomboxBlockEntity block) {
        this(syncId, playerInventory, block.item(), block.boomboxId(), block);
    }

    private BoomboxMenu(int syncId, Inventory playerInventory, ItemStack sourceStack, String boomboxId,
                        BoomboxBlockEntity block) {
        super(CustomDiscsMod.BOOMBOX_MENU, syncId);
        this.owner = playerInventory.player;
        this.sourceStack = sourceStack;
        this.boomboxId = boomboxId;
        this.block = block;
        this.container = new SimpleContainer(2);

        // Восстановление слота пластинки/альбома
        ItemContainerContents saved = this.sourceStack.get(DataComponents.CONTAINER);
        if (saved != null) {
            ItemStack restored = saved.copyOne();
            if (isPlayableItem(restored)) {
                this.container.setItem(DISC_SLOT, restored);
            }
        }
        if (this.container.getItem(DISC_SLOT).isEmpty()) {
            List<DiscTrackData> storedPlaylist = this.sourceStack.get(CustomDiscsMod.BOOMBOX_PLAYLIST);
            if (storedPlaylist != null && !storedPlaylist.isEmpty()) {
                this.container.setItem(DISC_SLOT, RecordedDiscItem.fromTracks(storedPlaylist));
            } else {
                DiscTrackData stored = this.sourceStack.get(CustomDiscsMod.BOOMBOX_TRACK);
                if (stored != null) {
                    this.container.setItem(DISC_SLOT, recordedDisc(stored));
                }
            }
        }

        // Восстановление съёмного слота антенны из HAS_ANTENNA
        if (Boolean.TRUE.equals(this.sourceStack.get(CustomDiscsMod.HAS_ANTENNA))) {
            this.container.setItem(ANTENNA_SLOT, new ItemStack(CustomDiscsMod.RADIO_ANTENNA));
        }

        // Записываем изменения только после восстановления обоих слотов.
        this.container.addListener(changed -> persistToBoombox());

        addSlot(new Slot(container, DISC_SLOT, DISC_X, DISC_Y) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return isPlayableItem(stack);
            }

            @Override
            public int getMaxStackSize() {
                return 1;
            }
        });

        addSlot(new Slot(container, ANTENNA_SLOT, ANTENNA_X, ANTENNA_Y) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return stack.is(CustomDiscsMod.RADIO_ANTENNA) || BukkitMedia.isKind(stack, "ANTENNA");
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
        return !BukkitMedia.tracks(stack).isEmpty();
    }

    public static List<DiscTrackData> tracksOf(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return List.of();
        if (stack.is(CustomDiscsMod.RECORDED_DISC)) {
            return RecordedDiscItem.getTracks(stack);
        }
        if (stack.is(CustomDiscsMod.ALBUM_COVER)) {
            return AlbumCoverItem.getAllTracks(stack);
        }
        return BukkitMedia.tracks(stack);
    }

    public static ItemStack recordedDisc(DiscTrackData data) {
        return RecordedDiscItem.fromTracks(List.of(data));
    }

    public String boomboxId() {
        return boomboxId;
    }

    public boolean isFor(BoomboxBlockEntity block) {
        return this.block == block;
    }

    public boolean hasAntenna() {
        ItemStack ant = container.getItem(ANTENNA_SLOT);
        return ant.is(CustomDiscsMod.RADIO_ANTENNA) || BukkitMedia.isKind(ant, "ANTENNA");
    }

    /** Все треки текущей пластинки или альбома в слоте (пустой список — слот пуст). */
    public List<DiscTrackData> playlist() {
        return tracksOf(container.getItem(DISC_SLOT));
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

        ItemStack slotItem = container.getItem(DISC_SLOT);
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

        if (hasAntenna()) {
            current.set(CustomDiscsMod.HAS_ANTENNA, true);
        } else {
            current.remove(CustomDiscsMod.HAS_ANTENNA);
        }
        if (block != null) block.setChanged();
        else owner.getInventory().setChanged();
    }

    private ItemStack findCurrentStack() {
        if (block != null) return block.isRemoved() ? ItemStack.EMPTY : block.item();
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
        return isSameBoombox(sourceStack) ? sourceStack : ItemStack.EMPTY;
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

        if (index == DISC_SLOT || index == ANTENNA_SLOT) {
            if (!moveItemStackTo(stack, INV_START, slots.size(), true)) return ItemStack.EMPTY;
        } else if (stack.is(CustomDiscsMod.RADIO_ANTENNA)) {
            if (!moveItemStackTo(stack, ANTENNA_SLOT, ANTENNA_SLOT + 1, false)) return ItemStack.EMPTY;
        } else if (isPlayableItem(stack)) {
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
        persistToBoombox();
        super.removed(player);
    }

    @Override
    public boolean stillValid(Player player) {
        if (owner == null || !owner.isAlive()) return false;
        if (owner.level() == null) return false;
        if (owner.level().isClientSide) return true;
        if (block != null) {
            return !block.isRemoved() && block.getLevel() == player.level()
                && player.canInteractWithBlock(block.getBlockPos(), 0.0);
        }
        return !boomboxId.isEmpty() && !findCurrentStack().isEmpty();
    }
}
