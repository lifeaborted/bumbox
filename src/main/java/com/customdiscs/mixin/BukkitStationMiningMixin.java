package com.customdiscs.mixin;

import com.customdiscs.item.BukkitMedia;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockBehaviour.BlockStateBase.class)
abstract class BukkitStationMiningMixin {
    @Inject(method = "getDestroyProgress", at = @At("HEAD"), cancellable = true)
    private void customdiscs$useStationHardness(Player player, BlockGetter level, BlockPos pos,
                                                CallbackInfoReturnable<Float> callback) {
        if (!((BlockState) (Object) this).is(Blocks.BARRIER) || !(level instanceof ClientLevel client)) return;
        var displays = client.getEntitiesOfClass(Display.ItemDisplay.class, new AABB(pos),
            display -> display.blockPosition().equals(pos));
        for (var display : displays) {
            var tags = BukkitMedia.tags(display.getItemStack());
            String kind = tags.getString("customdiscs:kind");
            if (tags.getBoolean("customdiscs:world_model") && ("PLAYER".equals(kind) || "RECORDER".equals(kind))) {
                callback.setReturnValue(Blocks.OAK_PLANKS.defaultBlockState().getDestroyProgress(player, level, pos));
                return;
            }
        }
    }
}
