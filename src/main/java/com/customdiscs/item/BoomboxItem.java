package com.customdiscs.item;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.AlbumEntry;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.menu.BoomboxMenu;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerFactory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;

import java.util.List;
import java.util.UUID;

/**
 * ПКМ по поверхности ставит бумбокс, Shift + ПКМ открывает его меню.
 */
public final class BoomboxItem extends BlockItem {
    public BoomboxItem(Block block, Properties properties) {
        super(block, properties.stacksTo(1));
    }

    public static void ensureId(ItemStack stack) {
        if (stack.getOrDefault(CustomDiscsMod.BOOMBOX_ID, "").isEmpty()) {
            stack.set(CustomDiscsMod.BOOMBOX_ID, UUID.randomUUID().toString());
        }
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!player.isShiftKeyDown()) return InteractionResultHolder.pass(stack);
        if (level.isClientSide) return InteractionResultHolder.success(stack);
        if (!(player instanceof ServerPlayer)) return InteractionResultHolder.pass(stack);
        if (!stack.is(CustomDiscsMod.BOOMBOX)) return InteractionResultHolder.pass(stack);
        ensureId(stack);
        ServerPlayer serverPlayer = (ServerPlayer) player;
        serverPlayer.openMenu(new ExtendedScreenHandlerFactory<String>() {
            @Override
            public String getScreenOpeningData(ServerPlayer player) {
                return stack.getOrDefault(CustomDiscsMod.BOOMBOX_ID, "");
            }

            @Override
            public Component getDisplayName() {
                return Component.translatable("container.customdiscs.boombox");
            }

            @Override
            public AbstractContainerMenu createMenu(int syncId, Inventory inventory, Player player) {
                return new BoomboxMenu(syncId, inventory, stack);
            }
        });
        return InteractionResultHolder.consume(stack);
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        Player player = ctx.getPlayer();
        if (player == null) return super.useOn(ctx);
        if (player.isShiftKeyDown()) return use(ctx.getLevel(), player, ctx.getHand()).getResult();

        InteractionResult result = place(new BlockPlaceContext(ctx));
        if (result.consumesAction() && !ctx.getLevel().isClientSide && player.hasInfiniteMaterials()) {
            // Transfer the item in creative too. Keeping a copy would duplicate the playback ID.
            player.setItemInHand(ctx.getHand(), ItemStack.EMPTY);
        }
        return result;
    }

    @Override
    public boolean isFoil(ItemStack stack) {
        return stack.has(CustomDiscsMod.BOOMBOX_TRACK) || stack.has(DataComponents.CONTAINER);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines,
                                TooltipFlag flag) {
        ItemContainerContents container = stack.get(DataComponents.CONTAINER);
        ItemStack inside = container == null ? ItemStack.EMPTY : container.copyOne();
        if (!inside.isEmpty() && inside.is(CustomDiscsMod.ALBUM_COVER)) {
            List<AlbumEntry> discs = inside.get(CustomDiscsMod.ALBUM_DISCS);
            int discCount = discs == null ? 0 : discs.size();
            lines.add(inside.getHoverName().copy().withStyle(ChatFormatting.GOLD));
            if (discCount > 0) {
                lines.add(Component.translatable("tooltip.customdiscs.album.header", discCount, discCount)
                    .withStyle(ChatFormatting.GRAY));
            }
            if (Boolean.TRUE.equals(stack.get(CustomDiscsMod.HAS_ANTENNA))) {
                lines.add(Component.translatable("tooltip.customdiscs.antenna.badge")
                    .withStyle(ChatFormatting.GOLD));
            }
            lines.add(Component.translatable("tooltip.customdiscs.boombox").withStyle(ChatFormatting.AQUA));
            return;
        }
        List<DiscTrackData> playlist = stack.get(CustomDiscsMod.BOOMBOX_PLAYLIST);
        DiscTrackData data = stack.get(CustomDiscsMod.BOOMBOX_TRACK);
        if (playlist != null && playlist.size() > 1) {
            lines.add(Component.translatable("tooltip.customdiscs.disc.playlist", playlist.size())
                .withStyle(ChatFormatting.GOLD));
            lines.add(Component.literal(playlist.get(0).displayName()).withStyle(ChatFormatting.GRAY));
        } else if (data != null) {
            lines.add(Component.literal(data.displayName()).withStyle(ChatFormatting.GRAY));
            int minutes = data.durationSec() / 60;
            int seconds = data.durationSec() % 60;
            lines.add(Component.literal(String.format("%s • %d:%02d",
                data.source().toUpperCase(java.util.Locale.ROOT), minutes, seconds))
                .withStyle(ChatFormatting.DARK_GRAY));
        }
        if (Boolean.TRUE.equals(stack.get(CustomDiscsMod.HAS_ANTENNA))) {
            lines.add(Component.translatable("tooltip.customdiscs.antenna.badge")
                .withStyle(ChatFormatting.GOLD));
        }
        lines.add(Component.translatable("tooltip.customdiscs.boombox")
            .withStyle(ChatFormatting.AQUA));
    }
}
