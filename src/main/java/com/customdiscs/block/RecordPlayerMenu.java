package com.customdiscs.block;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.menu.BoomboxMenu;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * Меню поставленной музыкальной станции: слот под записанную пластинку
 * (одиночную/многотрековую) или альбом с пластинками, плюс инвентарь игрока.
 */
public final class RecordPlayerMenu extends AbstractContainerMenu {
    public static final int GUI_WIDTH = 360;
    public static final int GUI_HEIGHT = 240;
    public static final int DISC_SLOT = 0;
    public static final int INV_START = 1;
    public static final int HOTBAR_START = 28;
    public static final int DISC_X = 14;
    public static final int DISC_Y = 26;
    public static final int INV_X = 99;
    public static final int INV_Y = 158;
    public static final int HOTBAR_Y = 216;

    private final Container discContainer;

    /** Конструктор для клиента: экземпляр создаётся по MenuType. */
    public RecordPlayerMenu(int syncId, Inventory playerInventory) {
        this(syncId, playerInventory, new SimpleContainer(1));
    }

    /** Серверный конструктор, привязанный к конкретному блоку в мире. */
    public RecordPlayerMenu(int syncId, Inventory playerInventory, RecordPlayerBlockEntity blockEntity) {
        this(syncId, playerInventory, (Container) blockEntity);
    }

    private RecordPlayerMenu(int syncId, Inventory playerInventory, Container discContainer) {
        super(CustomDiscsMod.RECORD_PLAYER_MENU, syncId);
        this.discContainer = discContainer;

        addSlot(new Slot(discContainer, 0, DISC_X, DISC_Y) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return BoomboxMenu.isPlayableItem(stack);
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

    public List<DiscTrackData> playlist() {
        return BoomboxMenu.tracksOf(discContainer.getItem(0));
    }

    public DiscTrackData discData() {
        List<DiscTrackData> tracks = playlist();
        return tracks.isEmpty() ? null : tracks.get(0);
    }

    public ItemStack insertedItem() {
        return discContainer.getItem(0);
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
            if (!BoomboxMenu.isPlayableItem(stack)
                || !moveItemStackTo(stack, DISC_SLOT, DISC_SLOT + 1, false)) {
                return ItemStack.EMPTY;
            }
        }
        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
        else slot.setChanged();
        return copy;
    }

    @Override
    public boolean stillValid(Player player) {
        if (discContainer instanceof RecordPlayerBlockEntity be) {
            return Container.stillValidBlockEntity(be, player);
        }
        return true;
    }
}
