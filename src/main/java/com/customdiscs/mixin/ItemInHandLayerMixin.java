package com.customdiscs.mixin;

import com.customdiscs.item.BukkitCreativeItems;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemInHandLayer.class)
abstract class ItemInHandLayerMixin {
    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void customdiscs$renderOnForearm(LivingEntity entity, ItemStack stack, ItemDisplayContext context,
                                             HumanoidArm side, PoseStack pose, MultiBufferSource buffers,
                                             int light, CallbackInfo ci) {
        if (!(entity instanceof Player) || !BukkitCreativeItems.isBoombox(stack)) return;
        ItemInHandLayer<?, ?> layer = (ItemInHandLayer<?, ?>) (Object) this;
        if (!(layer.getParentModel() instanceof PlayerModel<?> model)) return;
        ModelPart arm = side == HumanoidArm.RIGHT ? model.rightArm : model.leftArm;
        float scale = .70f;

        pose.pushPose();
        // Model parts use a downward Y axis. Anchor the bottom of the item on the top of the arm.
        pose.translate(arm.x / 16f, (arm.y - 2f) / 16f - .5f * scale, (arm.z - 7f) / 16f);
        pose.scale(-scale, -scale, scale);
        pose.mulPose(Axis.YP.rotationDegrees(side == HumanoidArm.RIGHT ? 110f : -110f));
        Minecraft.getInstance().getEntityRenderDispatcher().getItemInHandRenderer().renderItem(
            entity, stack, ItemDisplayContext.NONE, false, pose, buffers, light);
        pose.popPose();
        ci.cancel();
    }
}
