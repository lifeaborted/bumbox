package com.customdiscs.ui;

import com.customdiscs.block.RecordPlayerBlock;
import com.customdiscs.block.RecordPlayerBlockEntity;
import com.customdiscs.data.DiscTrackData;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;

/**
 * Рендерит живой OLED-дисплей на верхнем блоке 1×2 музыкальной станции:
 * обложка альбома, название/артист, прогресс-бар, ближайшая очередь UP NEXT (3 трека)
 * и анимированные бирюзовые полосы эквалайзера. При наличии антенны рисует её наверху.
 */
public final class RecordPlayerRenderer implements BlockEntityRenderer<RecordPlayerBlockEntity> {
    // Окно экрана внутри латунной рамки модели record_player_upper.json (на y = 1..2):
    // x = 2.2..13.8 (ширина 11.6/16), y = 1 + 2.5/16 .. 1 + 13.5/16 (высота 11.0/16), z = 1.30/16
    private static final float SCREEN_W_PX = 116.0f;
    private static final float SCREEN_H_PX = 110.0f;
    private static final float PX_SCALE = (11.6f / 16.0f) / SCREEN_W_PX;
    private static final float ORIGIN_X = 13.8f / 16.0f;
    private static final float ORIGIN_Y = 1.0f + 13.5f / 16.0f;
    private static final float ORIGIN_Z = 1.28f / 16.0f;

    private static final int OLED_BG = 0xFF0A1118;
    private static final int CYAN = 0xFF45D4C6;
    private static final int CYAN_DIM = 0xFF1C464D;
    private static final int BRASS = 0xFFE0B45C;
    private static final int WHITE = 0xFFF2F6FA;
    private static final int MUTED = 0xFF8E9AA8;
    private static final int DIVIDER = 0xFF20303E;

    private static ResourceLocation whiteTexture;

    public RecordPlayerRenderer(BlockEntityRendererProvider.Context context) {}

    @Override
    public boolean shouldRenderOffScreen(RecordPlayerBlockEntity be) {
        return true;
    }

    @Override
    public void render(RecordPlayerBlockEntity be, float partialTick, PoseStack poses,
                       MultiBufferSource buffers, int light, int overlay) {
        ensureWhiteTexture();
        poses.pushPose();
        poses.translate(0.5f, 0.0f, 0.5f);
        Direction facing = be.getBlockState().hasProperty(RecordPlayerBlock.FACING)
            ? be.getBlockState().getValue(RecordPlayerBlock.FACING) : Direction.NORTH;
        poses.mulPose(Axis.YP.rotationDegrees(180.0f - facing.toYRot()));
        poses.translate(-0.5f, 0.0f, -0.5f);

        // 1. 3D-антенна на крыше верхнего блока, если установлена
        if (be.hasAntenna()) {
            renderAntenna(poses.last(), buffers, light, overlay);
        }

        // 2. Сборка данных для OLED-экрана (приоритет онлайн-стриму этой станции, иначе диск/альбом)
        DiscTrackData current = be.trackData();
        boolean isPlaying = be.isPlaying() && !be.isPaused();
        float progress = 0.0f;
        List<String> upNext = new ArrayList<>();

        DiscTrackData online = RecordPlayerScreen.activeStreamDataFor(be.getBlockPos());
        if (online != null) {
            current = online;
            isPlaying = RecordPlayerScreen.isOnlineStreamPlaying();
            progress = RecordPlayerScreen.onlineProgress();
            upNext = RecordPlayerScreen.onlineUpcomingTitles(3);
        } else if (current != null) {
            int dur = Math.max(1, current.durationSec());
            progress = Math.max(0.0f, Math.min(1.0f, (be.ticksPlayed() / 20.0f) / dur));
            for (DiscTrackData u : be.upcomingTracks(3)) {
                upNext.add(u.title().isBlank() ? u.displayName() : u.title());
            }
        }

        // 3. Рисуем OLED-экран в локальной 2D-системе (0..116 × 0..110, +X вправо, +Y вниз)
        poses.pushPose();
        poses.translate(ORIGIN_X, ORIGIN_Y, ORIGIN_Z);
        poses.mulPose(Axis.YP.rotationDegrees(180.0f));
        poses.scale(PX_SCALE, -PX_SCALE, PX_SCALE);

        int fullBright = LightTexture.FULL_BRIGHT;
        PoseStack.Pose screenPose = poses.last();
        VertexConsumer quad = buffers.getBuffer(RenderType.entitySolid(whiteTexture));

        // Фон экрана
        rect(quad, screenPose, fullBright, overlay, 0, 0, SCREEN_W_PX, SCREEN_H_PX, 0.0f, OLED_BG);
        // Разделительная полоса
        rect(quad, screenPose, fullBright, overlay, 4, 44, SCREEN_W_PX - 4, 45, 0.02f, DIVIDER);

        // Индикатор антенны в правом верхнем углу
        if (be.hasAntenna()) {
            rect(quad, screenPose, fullBright, overlay, SCREEN_W_PX - 9, 4, SCREEN_W_PX - 4, 7, 0.02f, CYAN);
        }

        // Прогресс-бар
        float barX0 = 42, barX1 = 111, barY0 = 34, barY1 = 38;
        rect(quad, screenPose, fullBright, overlay, barX0, barY0, barX1, barY1, 0.02f, CYAN_DIM);
        if (progress > 0.005f) {
            rect(quad, screenPose, fullBright, overlay, barX0, barY0, barX0 + (barX1 - barX0) * progress, barY1, 0.04f, CYAN);
        }

        // Живые столбики мини-эквалайзера слева и справа от очереди (как на рендере!)
        long timeMs = System.currentTimeMillis();
        for (int i = 0; i < 4; i++) {
            float waveL = isPlaying ? (0.25f + 0.75f * (float) Math.abs(Math.sin(timeMs * 0.006 + i * 1.15))) : 0.15f;
            float waveR = isPlaying ? (0.25f + 0.75f * (float) Math.abs(Math.cos(timeMs * 0.0055 + i * 1.3))) : 0.15f;
            float hL = 18.0f * waveL;
            float hR = 18.0f * waveR;
            float lx = 4 + i * 3.5f;
            float rx = SCREEN_W_PX - 17 + i * 3.5f;
            rect(quad, screenPose, fullBright, overlay, lx, 104 - hL, lx + 2.5f, 104, 0.02f, CYAN);
            rect(quad, screenPose, fullBright, overlay, rx, 104 - hR, rx + 2.5f, 104, 0.02f, CYAN);
        }

        // Обложка слева сверху (34×34)
        ResourceLocation cover = current == null ? null : RecordPlayerCoverTextures.coverFor(current);
        if (cover != null) {
            VertexConsumer cov = buffers.getBuffer(RenderType.entityCutoutNoCull(cover));
            texturedRect(cov, screenPose, fullBright, overlay, 5, 6, 39, 40, 0.04f);
        } else {
            int discCol = current != null ? (0xFF000000 | current.labelColor()) : 0xFF1F2A36;
            rect(quad, screenPose, fullBright, overlay, 5, 6, 39, 40, 0.02f, 0xFF141B24);
            rect(quad, screenPose, fullBright, overlay, 12, 13, 32, 33, 0.04f, discCol);
            rect(quad, screenPose, fullBright, overlay, 19, 20, 25, 26, 0.06f, OLED_BG);
        }

        // Текст (название, артист, UP NEXT + 3 трека)
        Font font = Minecraft.getInstance().font;
        poses.pushPose();
        poses.translate(0, 0, 0.08f);
        if (current != null) {
            drawScaledText(font, poses, buffers, clip(font, current.title(), 78), 42, 7, 0.85f, WHITE, fullBright);
            String artist = current.artist().isBlank() ? current.source().toUpperCase() : current.artist();
            drawScaledText(font, poses, buffers, clip(font, artist, 84), 42, 18, 0.72f, MUTED, fullBright);
            String status = isPlaying ? "▶ PLAY" : (be.isPaused() ? "II PAUSE" : "■ READY");
            drawScaledText(font, poses, buffers, status, 42, 26, 0.62f, CYAN, fullBright);
        } else {
            drawScaledText(font, poses, buffers, "CUSTOM DISCS", 42, 11, 0.78f, BRASS, fullBright);
            drawScaledText(font, poses, buffers, be.hasAntenna() ? "ONLINE READY" : "NO DISC", 42, 22, 0.68f, MUTED, fullBright);
        }

        drawScaledText(font, poses, buffers, "UP NEXT", 37, 48, 0.76f, BRASS, fullBright);
        if (upNext.isEmpty()) {
            drawScaledText(font, poses, buffers, "—", 55, 66, 0.75f, MUTED, fullBright);
        } else {
            for (int i = 0; i < Math.min(3, upNext.size()); i++) {
                String line = (i + 1) + ". " + clip(font, upNext.get(i), 102);
                drawScaledText(font, poses, buffers, line, 21, 61 + i * 13, 0.68f, i == 0 ? WHITE : MUTED, fullBright);
            }
        }
        poses.popPose();

        poses.popPose(); // screenPose
        poses.popPose(); // blockPose
    }

    private static void renderAntenna(PoseStack.Pose pose, MultiBufferSource buffers, int light, int overlay) {
        VertexConsumer solid = buffers.getBuffer(RenderType.entitySolid(whiteTexture));
        // Железная база на крыше (y = 2.0 .. 2.06)
        drawBox(solid, pose, light, overlay, 11.2f / 16f, 2.0f, 11.2f / 16f, 14.0f / 16f, 2.06f, 14.0f / 16f, 0xFF5C626E);
        // Медный стержень (y = 2.06 .. 2.40)
        drawBox(solid, pose, light, overlay, 12.25f / 16f, 2.06f, 12.25f / 16f, 12.95f / 16f, 2.40f, 12.95f / 16f, 0xFFC6724A);
        // Светящийся аметистовый кристалл на вершине
        drawBox(solid, pose, LightTexture.FULL_BRIGHT, overlay, 12.0f / 16f, 2.40f, 12.0f / 16f, 13.2f / 16f, 2.50f, 13.2f / 16f, 0xFFB870F8);
    }

    private static void drawScaledText(Font font, PoseStack poses, MultiBufferSource buffers,
                                       String text, float x, float y, float scale, int color, int light) {
        poses.pushPose();
        poses.translate(x, y, 0.0f);
        poses.scale(scale, scale, 1.0f);
        font.drawInBatch(text, 0, 0, color, false, poses.last().pose(), buffers, Font.DisplayMode.NORMAL, 0, light);
        poses.popPose();
    }

    private static String clip(Font font, String s, int maxPx) {
        if (s == null) return "";
        if (font.width(s) <= maxPx) return s;
        return font.plainSubstrByWidth(s, Math.max(0, maxPx - font.width("…"))) + "…";
    }

    private static void ensureWhiteTexture() {
        if (whiteTexture != null) return;
        NativeImage pixel = new NativeImage(1, 1, false);
        pixel.setPixelRGBA(0, 0, 0xFFFFFFFF);
        whiteTexture = Minecraft.getInstance().getTextureManager()
            .register("customdiscs_record_player_white", new DynamicTexture(pixel));
    }

    private static void rect(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                             float x0, float y0, float x1, float y1, float z, int color) {
        vertex(out, pose, light, overlay, x0, y1, z, 0, 1, color, 0, 0, 1);
        vertex(out, pose, light, overlay, x1, y1, z, 1, 1, color, 0, 0, 1);
        vertex(out, pose, light, overlay, x1, y0, z, 1, 0, color, 0, 0, 1);
        vertex(out, pose, light, overlay, x0, y0, z, 0, 0, color, 0, 0, 1);
    }

    private static void texturedRect(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                                     float x0, float y0, float x1, float y1, float z) {
        vertex(out, pose, light, overlay, x0, y1, z, 0, 1, 0xFFFFFFFF, 0, 0, 1);
        vertex(out, pose, light, overlay, x1, y1, z, 1, 1, 0xFFFFFFFF, 0, 0, 1);
        vertex(out, pose, light, overlay, x1, y0, z, 1, 0, 0xFFFFFFFF, 0, 0, 1);
        vertex(out, pose, light, overlay, x0, y0, z, 0, 0, 0xFFFFFFFF, 0, 0, 1);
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
