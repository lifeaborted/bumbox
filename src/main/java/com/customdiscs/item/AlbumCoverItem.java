package com.customdiscs.item;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.AlbumEntry;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.data.ModConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;

public class AlbumCoverItem extends Item {
    public AlbumCoverItem(Properties properties) {
        super(properties);
    }

    /** true, если в обложке-альбоме лежит хотя бы одна пластинка с треками. */
    public static boolean hasDiscs(ItemStack stack) {
        return !getAllTracks(stack).isEmpty();
    }

    /** Возвращает все треки со всех пластинок внутри альбома в порядке добавления. */
    public static List<DiscTrackData> getAllTracks(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !stack.is(CustomDiscsMod.ALBUM_COVER)) {
            return List.of();
        }
        List<AlbumEntry> entries = stack.get(CustomDiscsMod.ALBUM_DISCS);
        if (entries == null || entries.isEmpty()) return List.of();
        List<DiscTrackData> all = new ArrayList<>();
        for (AlbumEntry entry : entries) {
            if (entry != null && entry.tracks() != null) {
                all.addAll(entry.tracks());
            }
        }
        return all.isEmpty() ? List.of() : List.copyOf(all);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack main = player.getItemInHand(hand);
        if (hand != InteractionHand.MAIN_HAND || !player.isShiftKeyDown()) {
            return InteractionResultHolder.pass(main);
        }
        ItemStack offhand = player.getOffhandItem();
        List<DiscTrackData> tracks = RecordedDiscItem.getTracks(offhand);
        if (tracks.isEmpty()) {
            return InteractionResultHolder.pass(main);
        }

        if (level.isClientSide) {
            return InteractionResultHolder.success(main);
        }

        int max = ModConfig.albumMaxDiscs();
        List<AlbumEntry> existing = main.get(CustomDiscsMod.ALBUM_DISCS);
        List<AlbumEntry> mutable = existing == null ? new ArrayList<>() : new ArrayList<>(existing);
        if (mutable.size() >= max) {
            player.displayClientMessage(
                Component.translatable("tooltip.customdiscs.album.full", mutable.size(), max),
                true
            );
            return InteractionResultHolder.fail(main);
        }

        mutable.add(new AlbumEntry(tracks));
        List<AlbumEntry> updated = List.copyOf(mutable);

        if (main.getCount() == 1) {
            main.set(CustomDiscsMod.ALBUM_DISCS, updated);
        } else {
            ItemStack singleAlbum = main.copyWithCount(1);
            singleAlbum.set(CustomDiscsMod.ALBUM_DISCS, updated);
            main.shrink(1);
            if (!player.getInventory().add(singleAlbum)) {
                player.drop(singleAlbum, false);
            }
        }

        if (!player.getAbilities().instabuild) {
            offhand.shrink(1);
        }
        level.playSound(null, player.blockPosition(), SoundEvents.BUNDLE_INSERT, SoundSource.PLAYERS, 0.8f, 1.0f);
        player.displayClientMessage(
            Component.translatable("tooltip.customdiscs.album.added", updated.size(), max),
            true
        );
        return InteractionResultHolder.success(main);
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        var face = ctx.getClickedFace();
        var player = ctx.getPlayer();
        if (player == null) return InteractionResult.FAIL;

        ItemStack stack = ctx.getItemInHand();
        List<AlbumEntry> album = stack.get(CustomDiscsMod.ALBUM_DISCS);
        if (album != null && !album.isEmpty()) {
            if (!ctx.getLevel().isClientSide) {
                player.displayClientMessage(
                    Component.translatable("tooltip.customdiscs.album.no_place"),
                    true
                );
            }
            return InteractionResult.FAIL;
        }

        var level = ctx.getLevel();
        var pos = ctx.getClickedPos().relative(face);
        if (!player.mayUseItemAt(pos, face, stack)) return InteractionResult.FAIL;

        Direction topDir = switch (face) {
            case UP -> player.getDirection();
            case DOWN -> player.getDirection().getOpposite();
            default -> Direction.UP;
        };

        int size = Math.clamp(stack.getOrDefault(CustomDiscsMod.COVER_SIZE, 1), 1, WallCover.MAX_POSTER_SIZE);
        var entity = new WallCover(CustomDiscsMod.WALL_COVER, level);
        entity.place(pos, face, topDir, stack, size);
        if (!entity.survives()) return InteractionResult.FAIL;

        if (!level.isClientSide) {
            level.addFreshEntity(entity);
            entity.playPlacementSound();
            stack.consume(1, player);
            if (size == 1 && !player.isShiftKeyDown()) {
                WallCover.tryMerge(entity);
            }
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext ctx, List<Component> lines, TooltipFlag flag) {
        int size = Math.clamp(stack.getOrDefault(CustomDiscsMod.COVER_SIZE, 1), 1, WallCover.MAX_POSTER_SIZE);
        lines.add(Component.translatable("tooltip.customdiscs.cover.size", size, size)
            .withStyle(ChatFormatting.GRAY));

        List<AlbumEntry> album = stack.get(CustomDiscsMod.ALBUM_DISCS);
        if (album != null && !album.isEmpty()) {
            int max = ModConfig.albumMaxDiscs();
            lines.add(Component.translatable("tooltip.customdiscs.album.header", album.size(), max)
                .withStyle(ChatFormatting.GOLD));
            int shown = 0;
            int totalTracks = 0;
            for (AlbumEntry entry : album) {
                totalTracks += entry.tracks().size();
            }
            for (int i = 0; i < album.size() && shown < 12; i++) {
                List<DiscTrackData> tracks = album.get(i).tracks();
                if (tracks.isEmpty()) continue;
                if (tracks.size() == 1) {
                    lines.add(Component.literal((i + 1) + ". " + tracks.get(0).displayName())
                        .withStyle(ChatFormatting.GRAY));
                    shown++;
                } else {
                    lines.add(Component.literal((i + 1) + ". " + tracks.get(0).displayName()
                        + " (+" + (tracks.size() - 1) + ")")
                        .withStyle(ChatFormatting.GRAY));
                    shown++;
                }
            }
            if (album.size() > shown) {
                lines.add(Component.translatable("tooltip.customdiscs.more_discs", album.size() - shown)
                    .withStyle(ChatFormatting.DARK_GRAY));
            } else if (totalTracks > album.size()) {
                lines.add(Component.translatable("tooltip.customdiscs.album.total_tracks", totalTracks)
                    .withStyle(ChatFormatting.DARK_GRAY));
            }
            lines.add(Component.translatable("tooltip.customdiscs.album.extract_hint")
                .withStyle(ChatFormatting.AQUA));
        } else {
            lines.add(Component.translatable("tooltip.customdiscs.album.insert_hint")
                .withStyle(ChatFormatting.DARK_GRAY));
        }
    }
}
