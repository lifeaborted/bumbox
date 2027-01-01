package com.customdiscs.ui;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.block.BoomboxBlock;
import com.customdiscs.block.BoomboxBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

public final class BoomboxRenderer implements BlockEntityRenderer<BoomboxBlockEntity> {
    private final ItemRenderer renderer;
    private final ItemStack modelItem = new ItemStack(CustomDiscsMod.BOOMBOX);

    public BoomboxRenderer(BlockEntityRendererProvider.Context context) {
        renderer = context.getItemRenderer();
    }

    @Override
    public void render(BoomboxBlockEntity boombox, float partialTick, PoseStack pose, MultiBufferSource buffers,
                       int light, int overlay) {
        pose.pushPose();
        pose.translate(.5, .5, .5);
        pose.mulPose(Axis.YP.rotationDegrees(-22.5f * BoomboxBlock.rotationIndex(boombox.getBlockState())));
        renderer.renderStatic(modelItem, ItemDisplayContext.NONE, light, overlay, pose, buffers, boombox.getLevel(), 0);
        pose.popPose();
    }
}
