package com.customdiscs.ui;

import com.customdiscs.item.WallCover;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

public class WallCoverRenderer extends EntityRenderer<WallCover> {
    public WallCoverRenderer(EntityRendererProvider.Context ctx) { super(ctx); }

    @Override
    public ResourceLocation getTextureLocation(WallCover entity) {
        return ResourceLocation.withDefaultNamespace("textures/item/paper.png");
    }

    @Override
    public void render(WallCover entity, float yaw, float partial, PoseStack poses,
                       MultiBufferSource buffers, int light) {
        Direction dir = entity.getDirection();
        Direction topDir = entity.topDirection();
        int size = entity.coverSize();
        Vec3 center = Vec3.atCenterOf(entity.getPos()).relative(dir, -0.5 + 1.0 / 32);
        Vec3 delta = center.subtract(entity.position());

        poses.pushPose();
        poses.translate(delta.x, delta.y, delta.z);
        if (dir == Direction.UP) {
            poses.mulPose(Axis.YP.rotationDegrees(180f - topDir.toYRot()));
            poses.mulPose(Axis.XP.rotationDegrees(-90f));
        } else if (dir == Direction.DOWN) {
            poses.mulPose(Axis.YP.rotationDegrees(-topDir.toYRot()));
            poses.mulPose(Axis.XP.rotationDegrees(90f));
        } else {
            poses.mulPose(Axis.YP.rotationDegrees(-dir.toYRot()));
        }
        poses.translate(-0.5, -0.5, -0.5);
        if (size > 1) poses.scale(size, size, 1);
        CoverRenderer.renderWall(entity.getItem(), size, poses, buffers, light, OverlayTexture.NO_OVERLAY);
        poses.popPose();
    }
}
