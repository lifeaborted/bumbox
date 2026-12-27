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
import java.util.Locale;

public class RecordedDiscItem extends Item {
    public RecordedDiscItem(Properties props) {
        super(props.stacksTo(1));
    }

    /** Возвращает все треки пластинки (плейлист или один основной трек). */
    public static List<DiscTrackData> getTracks(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.is(CustomDiscsMod.RECORDED_DISC)) {
            return List.of();
        }
        List<DiscTrackData> playlist = stack.get(CustomDiscsMod.DISC_PLAYLIST);
        if (playlist != null && !playlist.isEmpty()) {
            return List.copyOf(playlist);
        }
        DiscTrackData single = stack.get(CustomDiscsMod.DISC_TRACK_DATA);
        return single == null ? List.of() : List.of(single);
    }

    /** Создаёт записанную пластинку из списка треков (1 или несколько). */
    public static ItemStack fromTracks(List<DiscTrackData> tracks) {
        if (tracks == null || tracks.isEmpty()) return ItemStack.EMPTY;
        int limit = Math.min(tracks.size(), CustomDiscsMod.MAX_DISC_PLAYLIST_SIZE);
        List<DiscTrackData> normalized = List.copyOf(tracks.subList(0, limit));
        ItemStack stack = new ItemStack(CustomDiscsMod.RECORDED_DISC);
        stack.set(CustomDiscsMod.DISC_TRACK_DATA, normalized.get(0));
        if (normalized.size() > 1) {
            stack.set(CustomDiscsMod.DISC_PLAYLIST, normalized);
        }
        return stack;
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
        List<DiscTrackData> tracks = getTracks(stack);
        if (tracks.isEmpty()) return;

        DiscTrackData data = tracks.get(0);
        if (tracks.size() > 1) {
            lines.add(Component.translatable("tooltip.customdiscs.disc.playlist", tracks.size())
                .withStyle(ChatFormatting.GOLD));
            int shown = Math.min(8, tracks.size());
            for (int i = 0; i < shown; i++) {
                lines.add(Component.literal((i + 1) + ". " + tracks.get(i).displayName())
                    .withStyle(ChatFormatting.GRAY));
            }
            if (tracks.size() > shown) {
                lines.add(Component.translatable("tooltip.customdiscs.more_tracks", tracks.size() - shown)
                    .withStyle(ChatFormatting.DARK_GRAY));
            }
        } else {
            lines.add(Component.literal(data.displayName()).withStyle(ChatFormatting.GRAY));
            int min = data.durationSec() / 60;
            int sec = data.durationSec() % 60;
            lines.add(Component.literal(String.format(Locale.ROOT, "%s • %d:%02d",
                data.source().toUpperCase(Locale.ROOT), min, sec))
                .withStyle(ChatFormatting.DARK_GRAY));
        }
        lines.add(Component.translatable("customdiscs.print.hint").withStyle(ChatFormatting.AQUA));
    }
}
