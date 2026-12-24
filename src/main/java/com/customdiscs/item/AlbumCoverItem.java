package com.customdiscs.item;

import com.customdiscs.CustomDiscsMod;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;

public class AlbumCoverItem extends Item {
    public AlbumCoverItem(Properties properties) { super(properties); }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        var face = ctx.getClickedFace();
        var player = ctx.getPlayer();
        if (player == null) return InteractionResult.FAIL;

        var level = ctx.getLevel();
        var pos = ctx.getClickedPos().relative(face);
        if (!player.mayUseItemAt(pos, face, ctx.getItemInHand())) return InteractionResult.FAIL;

        Direction topDir = switch (face) {
            case UP -> player.getDirection();
            case DOWN -> player.getDirection().getOpposite();
            default -> Direction.UP;
        };

        var entity = new WallCover(CustomDiscsMod.WALL_COVER, level);
        entity.place(pos, face, topDir, ctx.getItemInHand(), 1);
        if (!entity.survives()) return InteractionResult.FAIL;

        if (!level.isClientSide) {
            level.addFreshEntity(entity);
            entity.playPlacementSound();
            ctx.getItemInHand().consume(1, player);
            if (!player.isShiftKeyDown()) {
                WallCover.tryMerge(entity);
            }
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
