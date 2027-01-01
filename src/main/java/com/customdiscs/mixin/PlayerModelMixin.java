package com.customdiscs.mixin;

import com.customdiscs.item.BukkitCreativeItems;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerModel.class)
abstract class PlayerModelMixin {
    @Inject(method = "setupAnim(Lnet/minecraft/world/entity/LivingEntity;FFFFF)V", at = @At("TAIL"))
    private void customdiscs$extendBoomboxArm(LivingEntity entity, float limbSwing, float limbSwingAmount,
                                              float age, float headYaw, float headPitch, CallbackInfo ci) {
        if (!(entity instanceof Player player) || player.isSpectator()) return;
        PlayerModel<?> model = (PlayerModel<?>) (Object) this;
        if (BukkitCreativeItems.isBoombox(player.getMainHandItem())) {
            customdiscs$extendArm(model, player.getMainArm());
        }
        if (BukkitCreativeItems.isBoombox(player.getOffhandItem())) {
            customdiscs$extendArm(model, player.getMainArm().getOpposite());
        }
    }

    private static void customdiscs$extendArm(PlayerModel<?> model, HumanoidArm side) {
        ModelPart arm = side == HumanoidArm.RIGHT ? model.rightArm : model.leftArm;
        ModelPart sleeve = side == HumanoidArm.RIGHT ? model.rightSleeve : model.leftSleeve;
        arm.xRot = -Mth.HALF_PI;
        arm.yRot = 0;
        arm.zRot = 0;
        sleeve.copyFrom(arm);
    }
}
