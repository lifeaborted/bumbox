package com.customdiscs.block;

import com.customdiscs.item.BukkitMedia;
import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.menu.BoomboxMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.List;

/**
 * Меню 2×2 музыкальной станции: слот под пластинку/альбом (DISC_SLOT)
 * и отдельный съёмный слот под Антенну связи (ANTENNA_SLOT).
 */
public final class RecordPlayerMenu extends AbstractContainerMenu {
    public static final int GUI_WIDTH = 230;
    public static final int GUI_HEIGHT = 236;
    public static final int DISC_SLOT = 0;
    public static final int ANTENNA_SLOT = 1;
    public static final int INV_START = 2;
    public static final int HOTBAR_START = 29;
    public static final int DISC_X = 11;
    public static final int DISC_Y = 19;
    public static final int ANTENNA_X = 11;
    public static final int ANTENNA_Y = 39;
    public static final int INV_X = 34;
    public static final int INV_Y = 158;
    public static final int HOTBAR_Y = 215;

    private final Container container;
    private final BlockPos blockPos;

    /** Клиентский конструктор для ExtendedScreenHandlerType. */
    public RecordPlayerMenu(int syncId, Inventory playerInventory, BlockPos pos) {
        this(syncId, playerInventory, new SimpleContainer(RecordPlayerBlockEntity.SLOT_COUNT), pos);
    }

    /** Серверный конструктор, привязанный к конкретному блоку в мире. */
    public RecordPlayerMenu(int syncId, Inventory playerInventory, RecordPlayerBlockEntity blockEntity) {
        this(syncId, playerInventory, (Container) blockEntity, blockEntity.getBlockPos());
    }

    private RecordPlayerMenu(int syncId, Inventory playerInventory, Container container, BlockPos blockPos) {
        super(CustomDiscsMod.RECORD_PLAYER_MENU, syncId);
        this.container = container;
        this.blockPos = blockPos == null ? BlockPos.ZERO : blockPos;

        addSlot(new Slot(container, DISC_SLOT, DISC_X, DISC_Y) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return BoomboxMenu.isPlayableItem(stack);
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

    public BlockPos blockPos() {
        return blockPos;
    }

    public RecordPlayerBlockEntity blockEntity(Level level) {
        if (level == null) return null;
        return level.getBlockEntity(blockPos) instanceof RecordPlayerBlockEntity be ? be : null;
    }

    public boolean hasAntenna() {
        ItemStack stack = container.getItem(ANTENNA_SLOT);
        return stack.is(CustomDiscsMod.RADIO_ANTENNA) || BukkitMedia.isKind(stack, "ANTENNA");
    }

    public List<DiscTrackData> playlist() {
        return BoomboxMenu.tracksOf(container.getItem(DISC_SLOT));
    }

    public DiscTrackData discData() {
        List<DiscTrackData> tracks = playlist();
        return tracks.isEmpty() ? null : tracks.get(0);
    }

    public ItemStack insertedItem() {
        return container.getItem(DISC_SLOT);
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
        } else if (BoomboxMenu.isPlayableItem(stack)) {
            if (!moveItemStackTo(stack, DISC_SLOT, DISC_SLOT + 1, false)) return ItemStack.EMPTY;
        } else {
            return ItemStack.EMPTY;
        }

        if (stack.isEmpty()) slot.setByPlayer(ItemStack.EMPTY);
        else slot.setChanged();
        return copy;
    }

    @Override
    public boolean stillValid(Player player) {
        if (container instanceof RecordPlayerBlockEntity be) {
            return Container.stillValidBlockEntity(be, player);
        }
        return true;
    }
}
