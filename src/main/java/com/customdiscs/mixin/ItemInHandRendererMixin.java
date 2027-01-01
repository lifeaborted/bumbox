package com.customdiscs.mixin;

import com.customdiscs.item.BukkitCreativeItems;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemInHandRenderer.class)
abstract class ItemInHandRendererMixin {
    @Shadow
    public abstract void renderItem(LivingEntity entity, ItemStack stack, ItemDisplayContext context,
                                    boolean leftHanded, PoseStack pose, MultiBufferSource buffers, int light);

    @Inject(method = "renderArmWithItem", at = @At("HEAD"), cancellable = true)
    private void customdiscs$renderBoomboxArm(AbstractClientPlayer player, float partialTick, float pitch,
                                              InteractionHand hand, float swing, ItemStack stack, float equip,
                                              PoseStack pose, MultiBufferSource buffers, int light, CallbackInfo ci) {
        if (player.isScoping() || !BukkitCreativeItems.isBoombox(stack)) return;
        if (!(Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(player) instanceof PlayerRenderer renderer)) {
            return;
        }
        HumanoidArm arm = hand == InteractionHand.MAIN_HAND ? player.getMainArm() : player.getMainArm().getOpposite();
        boolean right = arm == HumanoidArm.RIGHT;
        float side = right ? 1f : -1f;
        float scale = .70f;

        pose.pushPose();
        pose.translate(side * .48f, -.47f - equip * .58f, -.38f);
        if (!player.isInvisible()) {
            pose.pushPose();
            pose.mulPose(Axis.XP.rotationDegrees(-90));
            pose.translate(side * 5f / 16f, -2f / 16f, 0);
            if (right) renderer.renderRightHand(pose, buffers, light, player);
            else renderer.renderLeftHand(pose, buffers, light, player);
            pose.popPose();
        }
        pose.translate(0, 2f / 16f + .5f * scale, -7f / 16f);
        pose.mulPose(Axis.YP.rotationDegrees(side * 110f));
        pose.scale(scale, scale, scale);
        renderItem(player, stack, ItemDisplayContext.NONE, false, pose, buffers, light);
        pose.popPose();
        ci.cancel();
    }
}
