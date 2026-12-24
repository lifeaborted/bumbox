package com.customdiscs.ui;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.block.RecordPlayerBlock;
import com.customdiscs.block.RecordPlayerBlockEntity;
import com.customdiscs.data.DiscTrackData;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;

/**
 * Дорисовывает окно верхней вертикальной панели блочного проигрывателя:
 * настоящую обложку трека с двух сторон либо полупрозрачную стеклянную
 * вставку. Сам деревянный корпус, динамик, вертушка и рама — это baked-модель.
 */
public final class RecordPlayerRenderer implements BlockEntityRenderer<RecordPlayerBlockEntity> {
    // Окно внутри рамы модели: x=3.75..12.25, y=11.75..20.25 (в 1/16 блока).
    private static final float X0 = 3.75f / 16.0f;
    private static final float X1 = 12.25f / 16.0f;
    private static final float Y0 = 11.75f / 16.0f;
    private static final float Y1 = 20.25f / 16.0f;
    private static final float Z_FRONT = 11.5f / 16.0f - 0.0008f;
    private static final float Z_BACK = 13.0f / 16.0f + 0.0008f;
    private static final int GLASS_COLOR = 0x665CB9CE;
    private static ResourceLocation whiteTexture;

    public RecordPlayerRenderer(BlockEntityRendererProvider.Context context) {}

    @Override
    public void render(RecordPlayerBlockEntity be, float partialTick, PoseStack poses,
                       MultiBufferSource buffers, int light, int overlay) {
        poses.pushPose();
        poses.translate(0.5f, 0.0f, 0.5f);
        Direction facing = be.getBlockState().hasProperty(RecordPlayerBlock.FACING)
            ? be.getBlockState().getValue(RecordPlayerBlock.FACING) : Direction.NORTH;
        // Blockstate JSON поворачивает модель на facing.toYRot() - 180 градусов;
        // для PoseStack знак противоположный, как в BlockModelRotation.
        poses.mulPose(Axis.YP.rotationDegrees(180.0f - facing.toYRot()));
        poses.translate(-0.5f, 0.0f, -0.5f);
        PoseStack.Pose pose = poses.last();

        DiscTrackData data = be.trackData();
        ResourceLocation cover = data == null ? null : RecordPlayerCoverTextures.coverFor(data);
        if (cover != null) {
            VertexConsumer out = buffers.getBuffer(RenderType.entityCutoutNoCull(cover));
            drawCover(out, pose, light, overlay, true);
            drawCover(out, pose, light, overlay, false);
        } else {
            ensureWhiteTexture();
            VertexConsumer out = buffers.getBuffer(RenderType.entityTranslucent(whiteTexture));
            drawBox(out, pose, light, overlay,
                0.2375f, 0.7375f, 0.735f, 0.7625f, 1.2625f, 0.790f, GLASS_COLOR);
            drawHighlight(out, pose, light, overlay,
                0.260f, 0.748f, 0.318f, 0.748f, 0.385f, 1.252f, 0.327f, 1.252f, 0x34E8FBFF, true);
            drawHighlight(out, pose, light, overlay,
                0.665f, 0.748f, 0.694f, 0.748f, 0.724f, 1.252f, 0.695f, 1.252f, 0x24FFFFFF, true);
            drawHighlight(out, pose, light, overlay,
                0.260f, 0.748f, 0.318f, 0.748f, 0.385f, 1.252f, 0.327f, 1.252f, 0x24FFFFFF, false);
        }
        poses.popPose();
    }

    private static void ensureWhiteTexture() {
        if (whiteTexture != null) return;
        NativeImage pixel = new NativeImage(1, 1, false);
        pixel.setPixelRGBA(0, 0, 0xFFFFFFFF);
        whiteTexture = Minecraft.getInstance().getTextureManager()
            .register("customdiscs_record_player_white", new DynamicTexture(pixel));
    }

    private static void drawCover(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                                  boolean front) {
        float z = front ? Z_FRONT : Z_BACK;
        float nz = front ? -1.0f : 1.0f;
        if (front) {
            vertex(out, pose, light, overlay, X1, Y0, z, 0, 1, 0xFFFFFFFF, 0, 0, nz);
            vertex(out, pose, light, overlay, X0, Y0, z, 1, 1, 0xFFFFFFFF, 0, 0, nz);
            vertex(out, pose, light, overlay, X0, Y1, z, 1, 0, 0xFFFFFFFF, 0, 0, nz);
            vertex(out, pose, light, overlay, X1, Y1, z, 0, 0, 0xFFFFFFFF, 0, 0, nz);
        } else {
            vertex(out, pose, light, overlay, X0, Y0, z, 0, 1, 0xFFFFFFFF, 0, 0, nz);
            vertex(out, pose, light, overlay, X1, Y0, z, 1, 1, 0xFFFFFFFF, 0, 0, nz);
            vertex(out, pose, light, overlay, X1, Y1, z, 1, 0, 0xFFFFFFFF, 0, 0, nz);
            vertex(out, pose, light, overlay, X0, Y1, z, 0, 0, 0xFFFFFFFF, 0, 0, nz);
        }
    }

    private static void drawHighlight(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                                      float ax, float ay, float bx, float by,
                                      float cx, float cy, float dx, float dy, int color,
                                      boolean front) {
        if (front) {
            float z = 0.734f;
            vertex(out, pose, light, overlay, bx, by, z, 0, 1, color, 0, 0, -1);
            vertex(out, pose, light, overlay, ax, ay, z, 1, 1, color, 0, 0, -1);
            vertex(out, pose, light, overlay, dx, dy, z, 1, 0, color, 0, 0, -1);
            vertex(out, pose, light, overlay, cx, cy, z, 0, 0, color, 0, 0, -1);
        } else {
            float z = 0.791f;
            vertex(out, pose, light, overlay, ax, ay, z, 0, 1, color, 0, 0, 1);
            vertex(out, pose, light, overlay, bx, by, z, 1, 1, color, 0, 0, 1);
            vertex(out, pose, light, overlay, cx, cy, z, 1, 0, color, 0, 0, 1);
            vertex(out, pose, light, overlay, dx, dy, z, 0, 0, color, 0, 0, 1);
        }
    }

    private static void drawBox(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                                float x0, float y0, float z0, float x1, float y1, float z1, int color) {
        vertex(out, pose, light, overlay, x0, y0, z1, 0, 1, color, 0, 0, 1);
        vertex(out, pose, light, overlay, x1, y0, z1, 1, 1, color, 0, 0, 1);
        vertex(out, pose, light, overlay, x1, y1, z1, 1, 0, color, 0, 0, 1);
        vertex(out, pose, light, overlay, x0, y1, z1, 0, 0, color, 0, 0, 1);
        vertex(out, pose, light, overlay, x1, y0, z0, 0, 1, color, 0, 0, -1);
        vertex(out, pose, light, overlay, x0, y0, z0, 1, 1, color, 0, 0, -1);
        vertex(out, pose, light, overlay, x0, y1, z0, 1, 0, color, 0, 0, -1);
        vertex(out, pose, light, overlay, x1, y1, z0, 0, 0, color, 0, 0, -1);
        vertex(out, pose, light, overlay, x1, y0, z1, 0, 1, color, 1, 0, 0);
        vertex(out, pose, light, overlay, x1, y0, z0, 1, 1, color, 1, 0, 0);
        vertex(out, pose, light, overlay, x1, y1, z0, 1, 0, color, 1, 0, 0);
        vertex(out, pose, light, overlay, x1, y1, z1, 0, 0, color, 1, 0, 0);
        vertex(out, pose, light, overlay, x0, y0, z0, 0, 1, color, -1, 0, 0);
        vertex(out, pose, light, overlay, x0, y0, z1, 1, 1, color, -1, 0, 0);
        vertex(out, pose, light, overlay, x0, y1, z1, 1, 0, color, -1, 0, 0);
        vertex(out, pose, light, overlay, x0, y1, z0, 0, 0, color, -1, 0, 0);
        vertex(out, pose, light, overlay, x0, y1, z1, 0, 1, color, 0, 1, 0);
        vertex(out, pose, light, overlay, x1, y1, z1, 1, 1, color, 0, 1, 0);
        vertex(out, pose, light, overlay, x1, y1, z0, 1, 0, color, 0, 1, 0);
        vertex(out, pose, light, overlay, x0, y1, z0, 0, 0, color, 0, 1, 0);
        vertex(out, pose, light, overlay, x0, y0, z0, 0, 1, color, 0, -1, 0);
        vertex(out, pose, light, overlay, x1, y0, z0, 1, 1, color, 0, -1, 0);
        vertex(out, pose, light, overlay, x1, y0, z1, 1, 0, color, 0, -1, 0);
        vertex(out, pose, light, overlay, x0, y0, z1, 0, 0, color, 0, -1, 0);
    }

    private static void vertex(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                               float x, float y, float z, float u, float v, int color,
                               float nx, float ny, float nz) {
        out.addVertex(pose, x, y, z)
            .setColor(color)
            .setUv(u, v)
            .setOverlay(overlay)
            .setLight(light)
            .setNormal(pose, nx, ny, nz);
    }
}
