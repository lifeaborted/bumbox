package com.customdiscs.ui;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscTrackData;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

/**
 * Объёмная модель бумбокса. Никаких 16×16 спрайтов: корпус, динамики,
 * кассетный отсек, ручка и антенна собираются из вершин в коде. Стоя на земле
 * ({@link ItemDisplayContext#GROUND}), предмет получает верхнюю вертикальную
 * панель: с настоящей обложкой трека из аудиокэша либо со стеклянной вставкой,
 * если обложки нет.
 */
public final class BoomboxRenderer {
    private static final int SEGMENTS = 24;
    private static final float TAU = (float) (Math.PI * 2.0);

    private static final int C_INK = 0xFF06131D;
    private static final int C_BODY = 0xFF184455;
    private static final int C_BODY_HI = 0xFF2D6878;
    private static final int C_BODY_DARK = 0xFF102C39;
    private static final int C_FRONT = 0xFF0B202C;
    private static final int C_WINDOW = 0xFF071B26;
    private static final int C_BEZEL = 0xFF132D3B;
    private static final int C_RING = 0xFF426679;
    private static final int C_RING_HI = 0xFF91B8C5;
    private static final int C_CONE = 0xFF1F5262;
    private static final int C_CONE_DEEP = 0xFF0F2B38;
    private static final int C_CONE_HI = 0xFF2B7C8C;
    private static final int C_ACCENT = 0xFF4FE0D1;
    private static final int C_ACCENT_DIM = 0xFF287575;
    private static final int C_GOLD = 0xFFE2B85A;
    private static final int C_RED = 0xFFD7555E;
    private static final int C_HANDLE = 0xFF9AB1C0;
    private static final int C_HANDLE_HI = 0xFFD0E0E8;
    private static final int C_HANDLE_DARK = 0xFF314A5D;
    private static final int C_FOOT = 0xFF10232F;
    private static final int C_FRAME = 0xFF244756;
    private static final int C_FRAME_HI = 0xFF3C6476;
    private static final int C_GLASS = 0x665CB9CE;

    private static ResourceLocation whiteTexture;

    private BoomboxRenderer() {}

    public static void render(ItemStack stack, ItemDisplayContext mode, PoseStack poses,
                              MultiBufferSource buffers, int light, int overlay) {
        ensureWhiteTexture();
        PoseStack.Pose pose = poses.last();
        VertexConsumer solid = buffers.getBuffer(RenderType.entityCutoutNoCull(whiteTexture));

        drawFeet(solid, pose, light, overlay);
        drawBody(solid, pose, light, overlay);
        drawSpeakers(solid, pose, light, overlay);
        drawCassetteDeck(solid, pose, light, overlay);
        drawTopControls(solid, pose, light, overlay);
        drawHandle(solid, pose, light, overlay);
        drawAntenna(solid, pose, light, overlay);

        if (mode == ItemDisplayContext.GROUND) {
            drawUpperPanel(stack, pose, buffers, light, overlay);
        }
    }

    private static void ensureWhiteTexture() {
        if (whiteTexture != null) return;
        NativeImage pixel = new NativeImage(1, 1, false);
        pixel.setPixelRGBA(0, 0, 0xFFFFFFFF);
        whiteTexture = Minecraft.getInstance().getTextureManager()
            .register("customdiscs_boombox_white", new DynamicTexture(pixel));
    }

    private static void drawFeet(VertexConsumer out, PoseStack.Pose pose, int light, int overlay) {
        drawBox(out, pose, light, overlay, 0.155f, 0.000f, 0.300f, 0.245f, 0.110f, 0.405f, C_FOOT);
        drawBox(out, pose, light, overlay, 0.755f, 0.000f, 0.300f, 0.845f, 0.110f, 0.405f, C_FOOT);
        drawBox(out, pose, light, overlay, 0.155f, 0.000f, 0.630f, 0.245f, 0.110f, 0.735f, C_FOOT);
        drawBox(out, pose, light, overlay, 0.755f, 0.000f, 0.630f, 0.845f, 0.110f, 0.735f, C_FOOT);
    }

    private static void drawBody(VertexConsumer out, PoseStack.Pose pose, int light, int overlay) {
        drawBox(out, pose, light, overlay, 0.090f, 0.100f, 0.250f, 0.910f, 0.600f, 0.790f, C_BODY);
        drawBox(out, pose, light, overlay, 0.098f, 0.585f, 0.258f, 0.902f, 0.616f, 0.798f, C_BODY_HI);
        drawBox(out, pose, light, overlay, 0.110f, 0.120f, 0.778f, 0.890f, 0.585f, 0.798f, C_FRONT);
        drawBox(out, pose, light, overlay, 0.110f, 0.120f, 0.242f, 0.890f, 0.585f, 0.262f, C_BODY_DARK);

        // Боковые акценты и задние вентиляционные полосы.
        drawBox(out, pose, light, overlay, 0.092f, 0.180f, 0.600f, 0.101f, 0.520f, 0.670f, C_ACCENT_DIM);
        drawBox(out, pose, light, overlay, 0.899f, 0.180f, 0.600f, 0.908f, 0.520f, 0.670f, C_ACCENT_DIM);
        for (int i = 0; i < 5; i++) {
            float x = 0.250f + i * 0.085f;
            drawBox(out, pose, light, overlay, x, 0.220f, 0.238f, x + 0.050f, 0.285f, 0.247f, C_INK);
        }
    }

    private static void drawSpeakers(VertexConsumer out, PoseStack.Pose pose, int light, int overlay) {
        drawSpeaker(out, pose, light, overlay, 0.283f);
        drawSpeaker(out, pose, light, overlay, 0.717f);
    }

    private static void drawSpeaker(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                                    float cx) {
        float cy = 0.350f;
        drawCylinderSideZ(out, pose, light, overlay, cx, cy, 0.143f, 0.787f, 0.834f, C_BEZEL);
        drawRingZ(out, pose, light, overlay, cx, cy, 0.835f, 0.111f, 0.143f, C_RING);
        drawRingZ(out, pose, light, overlay, cx, cy, 0.836f, 0.128f, 0.137f, C_RING_HI);
        drawRingZ(out, pose, light, overlay, cx, cy, 0.834f, 0.108f, 0.113f, C_GOLD);

        drawFrustumRingZ(out, pose, light, overlay, cx, cy,
            0.072f, 0.818f, 0.111f, 0.832f, C_CONE);
        drawFrustumRingZ(out, pose, light, overlay, cx, cy,
            0.034f, 0.805f, 0.072f, 0.818f, C_CONE_DEEP);
        drawFrustumRingZ(out, pose, light, overlay, cx, cy,
            0.006f, 0.820f, 0.034f, 0.805f, C_CONE_HI);
        drawRingZ(out, pose, light, overlay, cx, cy, 0.8205f, 0.000f, 0.006f, C_ACCENT);
    }

    private static void drawCassetteDeck(VertexConsumer out, PoseStack.Pose pose, int light,
                                         int overlay) {
        drawBox(out, pose, light, overlay, 0.430f, 0.246f, 0.798f, 0.570f, 0.467f, 0.810f, C_INK);
        drawBox(out, pose, light, overlay, 0.442f, 0.258f, 0.811f, 0.558f, 0.455f, 0.815f, C_WINDOW);

        drawRingZ(out, pose, light, overlay, 0.468f, 0.340f, 0.816f, 0.000f, 0.026f, C_ACCENT_DIM);
        drawRingZ(out, pose, light, overlay, 0.468f, 0.340f, 0.817f, 0.010f, 0.017f, C_RING_HI);
        drawRingZ(out, pose, light, overlay, 0.532f, 0.340f, 0.816f, 0.000f, 0.026f, C_ACCENT_DIM);
        drawRingZ(out, pose, light, overlay, 0.532f, 0.340f, 0.817f, 0.010f, 0.017f, C_RING_HI);
        drawBox(out, pose, light, overlay, 0.487f, 0.322f, 0.8155f, 0.513f, 0.356f, 0.818f, C_RING);
        drawBox(out, pose, light, overlay, 0.462f, 0.282f, 0.8155f, 0.538f, 0.292f, 0.818f, C_RING);

        // Индикаторы громкости под кассетным окном.
        drawBox(out, pose, light, overlay, 0.440f, 0.485f, 0.799f, 0.470f, 0.498f, 0.805f, C_ACCENT);
        drawBox(out, pose, light, overlay, 0.475f, 0.485f, 0.799f, 0.505f, 0.498f, 0.805f, C_GOLD);
        drawBox(out, pose, light, overlay, 0.520f, 0.485f, 0.799f, 0.560f, 0.498f, 0.805f, C_ACCENT_DIM);

        // Небольшая табличка с названием на фронтальной панели.
        drawBox(out, pose, light, overlay, 0.432f, 0.535f, 0.800f, 0.568f, 0.565f, 0.806f, C_BODY_HI);
        drawBox(out, pose, light, overlay, 0.448f, 0.546f, 0.807f, 0.458f, 0.554f, 0.810f, C_ACCENT);
    }

    private static void drawTopControls(VertexConsumer out, PoseStack.Pose pose, int light,
                                        int overlay) {
        drawBox(out, pose, light, overlay, 0.155f, 0.613f, 0.585f, 0.215f, 0.646f, 0.675f, C_RED);
        drawBox(out, pose, light, overlay, 0.235f, 0.613f, 0.585f, 0.295f, 0.646f, 0.675f, C_GOLD);
        drawBox(out, pose, light, overlay, 0.315f, 0.613f, 0.585f, 0.375f, 0.646f, 0.675f, C_ACCENT);

        // Дорожки и ползунки эквалайзера на верхней крышке.
        drawBox(out, pose, light, overlay, 0.625f, 0.614f, 0.390f, 0.650f, 0.630f, 0.710f, C_INK);
        drawBox(out, pose, light, overlay, 0.625f, 0.614f, 0.545f, 0.650f, 0.630f, 0.710f, C_RING);
        drawBox(out, pose, light, overlay, 0.680f, 0.614f, 0.390f, 0.705f, 0.630f, 0.710f, C_INK);
        drawBox(out, pose, light, overlay, 0.680f, 0.614f, 0.475f, 0.705f, 0.630f, 0.710f, C_RING);
        drawBox(out, pose, light, overlay, 0.618f, 0.634f, 0.520f, 0.657f, 0.651f, 0.555f, C_ACCENT);
        drawBox(out, pose, light, overlay, 0.673f, 0.634f, 0.442f, 0.712f, 0.651f, 0.477f, C_ACCENT);
        drawBox(out, pose, light, overlay, 0.725f, 0.615f, 0.400f, 0.755f, 0.635f, 0.450f, C_RED);
    }

    private static void drawHandle(VertexConsumer out, PoseStack.Pose pose, int light, int overlay) {
        drawBox(out, pose, light, overlay, 0.230f, 0.606f, 0.470f, 0.275f, 0.765f, 0.520f, C_HANDLE_DARK);
        drawBox(out, pose, light, overlay, 0.725f, 0.606f, 0.470f, 0.770f, 0.765f, 0.520f, C_HANDLE_DARK);
        drawBox(out, pose, light, overlay, 0.230f, 0.730f, 0.470f, 0.770f, 0.780f, 0.520f, C_HANDLE);
        drawBox(out, pose, light, overlay, 0.275f, 0.776f, 0.478f, 0.725f, 0.786f, 0.512f, C_HANDLE_HI);
        drawBox(out, pose, light, overlay, 0.215f, 0.605f, 0.460f, 0.290f, 0.635f, 0.530f, C_BODY_DARK);
        drawBox(out, pose, light, overlay, 0.710f, 0.605f, 0.460f, 0.785f, 0.635f, 0.530f, C_BODY_DARK);
    }

    private static void drawAntenna(VertexConsumer out, PoseStack.Pose pose, int light, int overlay) {
        drawBox(out, pose, light, overlay, 0.816f, 0.610f, 0.620f, 0.886f, 0.684f, 0.690f, C_BODY_HI);
        drawBox(out, pose, light, overlay, 0.842f, 0.676f, 0.645f, 0.862f, 1.072f, 0.665f, C_HANDLE);
        drawBox(out, pose, light, overlay, 0.840f, 0.850f, 0.643f, 0.864f, 0.875f, 0.667f, C_ACCENT);
        drawBox(out, pose, light, overlay, 0.836f, 1.070f, 0.639f, 0.868f, 1.108f, 0.671f, C_GOLD);
    }

    private static void drawUpperPanel(ItemStack stack, PoseStack.Pose pose, MultiBufferSource buffers,
                                       int light, int overlay) {
        VertexConsumer solid = buffers.getBuffer(RenderType.entityCutoutNoCull(whiteTexture));

        // Крепление панели к верхней крышке бумбокса.
        drawBox(solid, pose, light, overlay, 0.385f, 0.605f, 0.275f, 0.615f, 0.690f, 0.345f, C_BODY_DARK);
        drawBox(solid, pose, light, overlay, 0.420f, 0.650f, 0.265f, 0.580f, 0.690f, 0.355f, C_FRAME_HI);

        // Квадратная вертикальная рама 0.64 × 0.64 с окном 0.55 × 0.55.
        drawBox(solid, pose, light, overlay, 0.180f, 0.680f, 0.285f, 0.225f, 1.320f, 0.361f, C_FRAME);
        drawBox(solid, pose, light, overlay, 0.775f, 0.680f, 0.285f, 0.820f, 1.320f, 0.361f, C_FRAME);
        drawBox(solid, pose, light, overlay, 0.225f, 1.275f, 0.285f, 0.775f, 1.320f, 0.361f, C_FRAME);
        drawBox(solid, pose, light, overlay, 0.225f, 0.680f, 0.285f, 0.775f, 0.725f, 0.361f, C_FRAME);

        // Внутренняя светящаяся окантовка и индикатор сверху.
        drawBox(solid, pose, light, overlay, 0.225f, 0.725f, 0.361f, 0.232f, 1.275f, 0.366f, C_ACCENT_DIM);
        drawBox(solid, pose, light, overlay, 0.768f, 0.725f, 0.361f, 0.775f, 1.275f, 0.366f, C_ACCENT_DIM);
        drawBox(solid, pose, light, overlay, 0.232f, 1.268f, 0.361f, 0.768f, 1.275f, 0.366f, C_ACCENT_DIM);
        drawBox(solid, pose, light, overlay, 0.232f, 0.725f, 0.361f, 0.768f, 0.732f, 0.366f, C_ACCENT_DIM);
        drawBox(solid, pose, light, overlay, 0.475f, 1.299f, 0.361f, 0.525f, 1.310f, 0.365f, C_ACCENT);

        DiscTrackData track = stack.get(CustomDiscsMod.BOOMBOX_TRACK);
        ResourceLocation cover = track == null ? null : CoverRenderer.trackCoverTexture(track);

        if (cover != null) {
            // Тёмная подложка, чтобы обложка читалась и с передней, и с задней стороны.
            drawBox(solid, pose, light, overlay, 0.215f, 0.715f, 0.300f, 0.785f, 1.285f, 0.330f, C_INK);
            drawBox(solid, pose, light, overlay, 0.215f, 0.715f, 0.340f, 0.785f, 1.285f, 0.345f, C_INK);

            VertexConsumer coverBuffer = buffers.getBuffer(RenderType.entityCutoutNoCull(cover));
            drawCoverQuad(coverBuffer, pose, light, overlay,
                0.232f, 0.732f, 0.768f, 1.268f, 0.367f, true);
            drawCoverQuad(coverBuffer, pose, light, overlay,
                0.232f, 0.732f, 0.768f, 1.268f, 0.279f, false);
        } else {
            // Обложки нет (или трек ещё не загружен) — только объёмная стеклянная панель.
            VertexConsumer glass = buffers.getBuffer(RenderType.entityTranslucent(whiteTexture));
            drawBox(glass, pose, light, overlay, 0.226f, 0.726f, 0.312f, 0.774f, 1.274f, 0.342f, C_GLASS);
            drawGlassHighlight(glass, pose, light, overlay,
                0.250f, 0.735f, 0.305f, 0.735f, 0.372f, 1.262f, 0.318f, 1.262f, 0x30E8FBFF);
            drawGlassHighlight(glass, pose, light, overlay,
                0.306f, 0.735f, 0.331f, 0.735f, 0.360f, 1.262f, 0.340f, 1.262f, 0x22FFFFFF);
            drawGlassHighlight(glass, pose, light, overlay,
                0.648f, 0.735f, 0.678f, 0.735f, 0.706f, 1.262f, 0.676f, 1.262f, 0x22FFFFFF);
        }
    }

    private static void drawCoverQuad(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                                      float x0, float y0, float x1, float y1, float z, boolean front) {
        if (front) {
            vertex(out, pose, light, overlay, x0, y0, z, 0.0f, 1.0f, 0xFFFFFFFF, 0.0f, 0.0f, 1.0f);
            vertex(out, pose, light, overlay, x1, y0, z, 1.0f, 1.0f, 0xFFFFFFFF, 0.0f, 0.0f, 1.0f);
            vertex(out, pose, light, overlay, x1, y1, z, 1.0f, 0.0f, 0xFFFFFFFF, 0.0f, 0.0f, 1.0f);
            vertex(out, pose, light, overlay, x0, y1, z, 0.0f, 0.0f, 0xFFFFFFFF, 0.0f, 0.0f, 1.0f);
        } else {
            vertex(out, pose, light, overlay, x1, y0, z, 0.0f, 1.0f, 0xFFFFFFFF, 0.0f, 0.0f, -1.0f);
            vertex(out, pose, light, overlay, x0, y0, z, 1.0f, 1.0f, 0xFFFFFFFF, 0.0f, 0.0f, -1.0f);
            vertex(out, pose, light, overlay, x0, y1, z, 1.0f, 0.0f, 0xFFFFFFFF, 0.0f, 0.0f, -1.0f);
            vertex(out, pose, light, overlay, x1, y1, z, 0.0f, 0.0f, 0xFFFFFFFF, 0.0f, 0.0f, -1.0f);
        }
    }

    private static void drawGlassHighlight(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                                           float ax, float ay, float bx, float by,
                                           float cx, float cy, float dx, float dy, int color) {
        vertex(out, pose, light, overlay, ax, ay, 0.343f, 0.5f, 0.5f, color, 0.0f, 0.0f, 1.0f);
        vertex(out, pose, light, overlay, bx, by, 0.343f, 0.5f, 0.5f, color, 0.0f, 0.0f, 1.0f);
        vertex(out, pose, light, overlay, cx, cy, 0.343f, 0.5f, 0.5f, color, 0.0f, 0.0f, 1.0f);
        vertex(out, pose, light, overlay, dx, dy, 0.343f, 0.5f, 0.5f, color, 0.0f, 0.0f, 1.0f);
    }

    private static void drawBox(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                                float x0, float y0, float z0, float x1, float y1, float z1, int color) {
        int front = shade(color, 1.00f);
        int back = shade(color, 0.62f);
        int right = shade(color, 0.82f);
        int left = shade(color, 0.71f);
        int top = shade(color, 1.18f);
        int bottom = shade(color, 0.46f);

        emitQuad(out, pose, light, overlay, front, 0.0f, 0.0f, 1.0f,
            x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1);
        emitQuad(out, pose, light, overlay, back, 0.0f, 0.0f, -1.0f,
            x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0);
        emitQuad(out, pose, light, overlay, right, 1.0f, 0.0f, 0.0f,
            x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1);
        emitQuad(out, pose, light, overlay, left, -1.0f, 0.0f, 0.0f,
            x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0);
        emitQuad(out, pose, light, overlay, top, 0.0f, 1.0f, 0.0f,
            x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0);
        emitQuad(out, pose, light, overlay, bottom, 0.0f, -1.0f, 0.0f,
            x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
    }

    private static void drawCylinderSideZ(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                                          float cx, float cy, float radius, float z0, float z1, int color) {
        float shaded = shade(color, 0.92f);
        float rim = shade(color, 1.12f);
        for (int i = 0; i < SEGMENTS; i++) {
            float a0 = i * TAU / SEGMENTS;
            float a1 = (i + 1) * TAU / SEGMENTS;
            float c0 = (float) Math.cos(a0), s0 = (float) Math.sin(a0);
            float c1 = (float) Math.cos(a1), s1 = (float) Math.sin(a1);
            float nx = (c0 + c1) * 0.5f;
            float ny = (s0 + s1) * 0.5f;
            float len = (float) Math.sqrt(nx * nx + ny * ny);
            nx /= len;
            ny /= len;
            vertex(out, pose, light, overlay, cx + c0 * radius, cy + s0 * radius, z1,
                0.5f, 0.5f, rim, nx, ny, 0.0f);
            vertex(out, pose, light, overlay, cx + c0 * radius, cy + s0 * radius, z0,
                0.5f, 0.5f, shaded, nx, ny, 0.0f);
            vertex(out, pose, light, overlay, cx + c1 * radius, cy + s1 * radius, z0,
                0.5f, 0.5f, shaded, nx, ny, 0.0f);
            vertex(out, pose, light, overlay, cx + c1 * radius, cy + s1 * radius, z1,
                0.5f, 0.5f, rim, nx, ny, 0.0f);
        }
    }

    private static void drawRingZ(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                                  float cx, float cy, float z, float rInner, float rOuter, int color) {
        for (int i = 0; i < SEGMENTS; i++) {
            float a0 = i * TAU / SEGMENTS;
            float a1 = (i + 1) * TAU / SEGMENTS;
            float c0 = (float) Math.cos(a0), s0 = (float) Math.sin(a0);
            float c1 = (float) Math.cos(a1), s1 = (float) Math.sin(a1);
            vertex(out, pose, light, overlay, cx + c0 * rInner, cy + s0 * rInner, z,
                0.5f, 0.5f, color, 0.0f, 0.0f, 1.0f);
            vertex(out, pose, light, overlay, cx + c0 * rOuter, cy + s0 * rOuter, z,
                0.5f, 0.5f, color, 0.0f, 0.0f, 1.0f);
            vertex(out, pose, light, overlay, cx + c1 * rOuter, cy + s1 * rOuter, z,
                0.5f, 0.5f, color, 0.0f, 0.0f, 1.0f);
            vertex(out, pose, light, overlay, cx + c1 * rInner, cy + s1 * rInner, z,
                0.5f, 0.5f, color, 0.0f, 0.0f, 1.0f);
        }
    }

    private static void drawFrustumRingZ(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                                         float cx, float cy, float rInner, float zInner,
                                         float rOuter, float zOuter, int color) {
        float slope = (zOuter - zInner) / (rOuter - rInner);
        for (int i = 0; i < SEGMENTS; i++) {
            float a0 = i * TAU / SEGMENTS;
            float a1 = (i + 1) * TAU / SEGMENTS;
            float c0 = (float) Math.cos(a0), s0 = (float) Math.sin(a0);
            float c1 = (float) Math.cos(a1), s1 = (float) Math.sin(a1);
            float cm = (float) Math.cos((a0 + a1) * 0.5f);
            float sm = (float) Math.sin((a0 + a1) * 0.5f);
            float nx = -slope * cm;
            float ny = -slope * sm;
            float len = (float) Math.sqrt(nx * nx + ny * ny + 1.0f);
            nx /= len;
            ny /= len;
            float nz = 1.0f / len;
            vertex(out, pose, light, overlay, cx + c0 * rInner, cy + s0 * rInner, zInner,
                0.5f, 0.5f, color, nx, ny, nz);
            vertex(out, pose, light, overlay, cx + c0 * rOuter, cy + s0 * rOuter, zOuter,
                0.5f, 0.5f, color, nx, ny, nz);
            vertex(out, pose, light, overlay, cx + c1 * rOuter, cy + s1 * rOuter, zOuter,
                0.5f, 0.5f, color, nx, ny, nz);
            vertex(out, pose, light, overlay, cx + c1 * rInner, cy + s1 * rInner, zInner,
                0.5f, 0.5f, color, nx, ny, nz);
        }
    }

    private static void emitQuad(VertexConsumer out, PoseStack.Pose pose, int light, int overlay,
                                 int color, float nx, float ny, float nz,
                                 float ax, float ay, float az, float bx, float by, float bz,
                                 float cx, float cy, float cz, float dx, float dy, float dz) {
        vertex(out, pose, light, overlay, ax, ay, az, 0.5f, 0.5f, color, nx, ny, nz);
        vertex(out, pose, light, overlay, bx, by, bz, 0.5f, 0.5f, color, nx, ny, nz);
        vertex(out, pose, light, overlay, cx, cy, cz, 0.5f, 0.5f, color, nx, ny, nz);
        vertex(out, pose, light, overlay, dx, dy, dz, 0.5f, 0.5f, color, nx, ny, nz);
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

    private static int shade(int color, float factor) {
        int alpha = color & 0xFF000000;
        int red = Math.min(255, Math.max(0, Math.round(((color >> 16) & 255) * factor)));
        int green = Math.min(255, Math.max(0, Math.round(((color >> 8) & 255) * factor)));
        int blue = Math.min(255, Math.max(0, Math.round((color & 255) * factor)));
        return alpha | (red << 16) | (green << 8) | blue;
    }
}
