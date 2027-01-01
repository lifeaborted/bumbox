package com.customdiscs.mixin;

import com.customdiscs.item.BukkitCreativeItems;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(BlockItem.class)
abstract class BukkitBlockItemMixin {
    @Inject(method = "place", at = @At("HEAD"), cancellable = true)
    private void customdiscs$skipCarrierPrediction(BlockPlaceContext context,
                                                  CallbackInfoReturnable<InteractionResult> callback) {
        if (!context.getLevel().isClientSide) return;
        switch (BukkitCreativeItems.tags(context.getItemInHand()).getString("customdiscs:kind")) {
            case "BOOMBOX", "PLAYER", "RECORDER" -> callback.setReturnValue(InteractionResult.SUCCESS);
            default -> { }
        }
    }
}
