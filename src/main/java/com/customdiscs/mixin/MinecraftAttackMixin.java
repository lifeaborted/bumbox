package com.customdiscs.mixin;

import com.customdiscs.CustomDiscsMod;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftAttackMixin {
    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void customdiscs$preventRepeatedPlaybackToggle(boolean attacking, CallbackInfo ci) {
        Minecraft client = (Minecraft) (Object) this;
        if (attacking && client.gameMode != null && client.player != null && client.level != null
            && !client.player.isSpectator() && client.player.isShiftKeyDown()
            && client.hitResult instanceof BlockHitResult hit) {
            BlockState state = client.level.getBlockState(hit.getBlockPos());
            if (state.is(CustomDiscsMod.BOOMBOX_BLOCK) || state.is(CustomDiscsMod.RECORD_PLAYER_BLOCK)) {
                client.gameMode.stopDestroyBlock();
                ci.cancel();
            }
        }
    }
}
