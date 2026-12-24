// src/main/java/com/customdiscs/item/RecordedDiscItem.java
package com.customdiscs.item;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscTrackData;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.JukeboxBlock;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.List;

public class RecordedDiscItem extends Item {
    public RecordedDiscItem(Properties props) {
        super(props.stacksTo(1));
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        Level level = ctx.getLevel();
        BlockPos pos = ctx.getClickedPos();
        BlockState state = level.getBlockState(pos);

        if (!state.is(Blocks.JUKEBOX) || state.getValue(JukeboxBlock.HAS_RECORD)) {
            return InteractionResult.PASS;
        }
        ItemStack stack = ctx.getItemInHand();
        if (!stack.has(CustomDiscsMod.DISC_TRACK_DATA)) {
            return InteractionResult.PASS;
        }
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof JukeboxBlockEntity jukebox) {
            Player player = ctx.getPlayer();
            ItemStack inserted = stack.consumeAndReturn(1, player);
            jukebox.setTheItem(inserted);
            if (player != null) player.awardStat(Stats.PLAY_RECORD);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext ctx, List<Component> lines, TooltipFlag flag) {
        DiscTrackData data = stack.get(CustomDiscsMod.DISC_TRACK_DATA);
        if (data != null) {
            lines.add(Component.literal(data.displayName()).withStyle(ChatFormatting.GRAY));
            lines.add(Component.translatable("customdiscs.print.hint").withStyle(ChatFormatting.AQUA));
            int min = data.durationSec() / 60;
            int sec = data.durationSec() % 60;
            lines.add(Component.literal(String.format("%s • %d:%02d", data.source().toUpperCase(), min, sec))
                .withStyle(ChatFormatting.DARK_GRAY));
        }
    }
}
