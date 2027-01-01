package com.customdiscs.ui;

import com.customdiscs.item.BukkitMedia;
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

import java.util.List;
import java.util.Locale;

/**
 * Рендерит широкий 2×1 OLED-дисплей на верхних блоках 2×2 музыкальной станции:
 * - Левый дисплей: крупная обложка, название/артист (с прокруткой), статус,
 *   прогресс-бар с таймером и живые столбики эквалайзера;
 * - Правый дисплей: очередь UP NEXT с абсолютной нумерацией от начала списка и
 *   плавной горизонтальной прокруткой длинных названий без обрезки многоточием;
 * - При вставленной антенне рисует 3D-антенну в едином ретро-модерн стиле на крыше.
 */
public final class RecordPlayerRenderer implements BlockEntityRenderer<RecordPlayerBlockEntity> {
    // Общее окно экрана по ширине тонкого центрального 2×1 монитора (UPPER_LEFT + UPPER_RIGHT):
    // x = +14.2/16 .. -14.2/16 (ширина 28.4/16), y = 1+2.6/16 .. 1+13.8/16 (высота 11.2/16), z = 7.36/16
    private static final float SCREEN_W_PX = 284.0f;
    private static final float SCREEN_H_PX = 112.0f;
    private static final float PX_SCALE = (28.4f / 16.0f) / SCREEN_W_PX;
    private static final float ORIGIN_X = 14.2f / 16.0f;
    private static final float ORIGIN_Y = 1.0f + 13.8f / 16.0f;
    private static final float ORIGIN_Z = 7.36f / 16.0f;

    private static final int OLED_BG = 0xFF161616;
    private static final int PANEL_ALT = 0xFF1C1C1C;
    private static final int CYAN = 0xFF99FFE4;
    private static final int CYAN_DIM = 0xFF1C1C1C;
    private static final int BRASS = 0xFFFFC799;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int MUTED = 0xFFA0A0A0;
    private static final int DIM = 0xFF7E7E7E;
    private static final int DIVIDER = 0xFF2B2B2B;

    private static ResourceLocation whiteTexture;

    public RecordPlayerRenderer(BlockEntityRendererProvider.Context context) {}

    @Override
    public boolean shouldRenderOffScreen(RecordPlayerBlockEntity be) {
        return true;
    }

    @Override
    public void render(RecordPlayerBlockEntity be, float partialTick, PoseStack poses,
                       MultiBufferSource buffers, int light, int overlay) {
        if (be.getLevel() == null || !be.getBlockState().hasProperty(RecordPlayerBlock.FACING)) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && be.getBlockPos().distToCenterSqr(mc.player.position()) > 48.0 * 48.0) return;
        long renderStart = com.customdiscs.audio.PerfMonitor.start();
        Direction facing = be.getBlockState().getValue(RecordPlayerBlock.FACING);
        // Не рисуем висящий в воздухе экран или антенну, если верхние блоки 2×2 отсутствуют
        if (!RecordPlayerBlock.isStructureComplete(be.getLevel(), be.getBlockPos(), facing)) return;

        // 1. Сборка данных для левого и правого дисплеев
        DiscTrackData current = be.trackData();
        boolean isPlaying = be.isPlaying() && !be.isPaused();
        boolean isPaused = be.isPaused();
        boolean isOnline = false;
        int currentTrackNum = current != null ? (be.trackIndex() + 1) : 0;
        int totalTracks = be.playlist().size();
        int elapsedSec = 0;
        int totalSec = current != null ? Math.max(1, current.durationSec()) : 0;
        float progress = 0.0f;
        List<RecordPlayerBlockEntity.QueueEntry> upNext;

        DiscTrackData online = RecordPlayerScreen.activeStreamDataFor(be.getBlockPos());
        if (online != null && be.hasAntenna()) {
            isOnline = true;
            current = online;
            isPlaying = RecordPlayerScreen.isOnlineStreamPlaying();
            isPaused = RecordPlayerScreen.isOnlineStreamPaused();
            progress = RecordPlayerScreen.onlineProgress();
            totalSec = Math.max(1, online.durationSec());
            elapsedSec = Math.min(totalSec, Math.round(totalSec * progress));
            currentTrackNum = RecordPlayerScreen.activeOnlineTrackNumber();
            totalTracks = RecordPlayerScreen.onlineQueueSize();
            upNext = RecordPlayerScreen.onlineUpcomingEntries(5);
        } else {
            if (current != null) {
                totalSec = Math.max(1, current.durationSec());
                elapsedSec = (int) Math.min(totalSec, be.ticksPlayed() / 20L);
                progress = Math.max(0.0f, Math.min(1.0f, (be.ticksPlayed() / 20.0f) / totalSec));
            }
            upNext = be.upcomingEntries(5);
        }

        poses.pushPose();
        poses.translate(0.5f, 0.0f, 0.5f);
        poses.mulPose(Axis.YP.rotationDegrees(180.0f - facing.toYRot()));
        poses.translate(-0.5f, 0.0f, -0.5f);
        renderPanel(poses, buffers, light, overlay, current, isPlaying, isPaused, isOnline, be.hasAntenna(),
            currentTrackNum, totalTracks, elapsedSec, totalSec, progress, upNext);
        poses.popPose();
        com.customdiscs.audio.PerfMonitor.check("record-player-render", renderStart, 4.0, "");
    }

    public static void renderBukkitPanel(net.minecraft.nbt.CompoundTag state, PoseStack poses,
                                         MultiBufferSource buffers, int light, int overlay) {
        var tracks = BukkitMedia.tracks(state);
        int index = Math.max(0, Math.min(tracks.size() - 1, state.getInt("customdiscs:track_index")));
        DiscTrackData current = tracks.isEmpty() ? null : tracks.get(index);
        boolean live = state.contains("customdiscs:live_title");
        if (live) {
            current = new DiscTrackData("", "", state.getString("customdiscs:live_source"),
                state.getString("customdiscs:live_artist"), state.getString("customdiscs:live_title"),
                state.getInt("customdiscs:live_duration"), state.getInt("customdiscs:live_color"));
        }
        int duration = current == null ? 0 : current.durationSec();
        int elapsed = Math.min(duration, state.getInt("customdiscs:elapsed"));
        var next = new java.util.ArrayList<RecordPlayerBlockEntity.QueueEntry>();
        for (int i : state.getIntArray("customdiscs:queue")) {
            if (i >= 0 && i < tracks.size() && next.size() < 5) {
                next.add(new RecordPlayerBlockEntity.QueueEntry(i + 1, tracks.get(i).displayName()));
            }
        }
        if (live) {
            int[] numbers = state.getIntArray("customdiscs:live_queue_numbers");
            String[] labels = state.getString("customdiscs:live_queue_labels").split("\n", -1);
            for (int i = 0; i < Math.min(5, Math.min(numbers.length, labels.length)); i++) {
                next.add(new RecordPlayerBlockEntity.QueueEntry(numbers[i], labels[i]));
            }
        }
        poses.pushPose();
        poses.translate(-0.5f, -0.5f, -0.5f);
        renderPanel(poses, buffers, light, overlay, current, state.getBoolean("customdiscs:playing"),
            state.getBoolean("customdiscs:paused"), state.getBoolean("customdiscs:broadcast"),
            state.getBoolean("customdiscs:antenna"),
            live ? state.getInt("customdiscs:live_number") : (current == null ? 0 : index + 1),
            live ? state.getInt("customdiscs:live_total") : tracks.size(), elapsed, duration,
            duration == 0 ? 0f : elapsed / (float) duration, next);
        poses.popPose();
    }

    private static void renderPanel(PoseStack poses, MultiBufferSource buffers, int light, int overlay,
                                    DiscTrackData current, boolean isPlaying, boolean isPaused, boolean isOnline,
                                    boolean hasAntenna, int currentTrackNum, int totalTracks, int elapsedSec,
                                    int totalSec, float progress, List<RecordPlayerBlockEntity.QueueEntry> upNext) {
        ensureWhiteTexture();
        // 2. 3D-антенна на крыше правого верхнего блока (строго в стиле станции!)
        if (hasAntenna) {
            renderRetroAntenna(poses.last(), buffers, light, overlay, isOnline && isPlaying);
        }

        // 3. Широкий 2×1 OLED-дисплей (276×114 px, односторонний, полностью закрыт корпусом сзади)
        poses.pushPose();
        poses.translate(ORIGIN_X, ORIGIN_Y, ORIGIN_Z);
        poses.mulPose(Axis.YP.rotationDegrees(180.0f));
        poses.scale(PX_SCALE, -PX_SCALE, PX_SCALE);

        int fullBright = LightTexture.FULL_BRIGHT;
        PoseStack.Pose screenPose = poses.last();
        VertexConsumer quad = buffers.getBuffer(RenderType.entitySolid(whiteTexture));
        long timeMs = System.currentTimeMillis();

        // Основной фон + вертикальный разделитель левой и правой секций
        rect(quad, screenPose, fullBright, overlay, 0, 0, SCREEN_W_PX, SCREEN_H_PX, 0.0f, OLED_BG);
        rect(quad, screenPose, fullBright, overlay, 141, 5, 143, SCREEN_H_PX - 5, 0.02f, DIVIDER);

        // Верхняя полоска заголовков на обоих экранах
        rect(quad, screenPose, fullBright, overlay, 4, 16, 137, 17, 0.02f, DIVIDER);
        rect(quad, screenPose, fullBright, overlay, 147, 16, SCREEN_W_PX - 4, 17, 0.02f, DIVIDER);

        // === ЛЕВАЯ СЕКЦИЯ (0..140): обложка + инфо + прогресс-бар + эквалайзер ===
        // Рамка обложки (52×52)
        rect(quad, screenPose, fullBright, overlay, 6, 22, 60, 76, 0.02f, DIVIDER);
        ResourceLocation cover = current == null ? null : RecordPlayerCoverTextures.coverFor(current);
        if (cover == null) {
            int discCol = current != null ? (0xFF000000 | current.labelColor()) : 0xFF22303E;
            rect(quad, screenPose, fullBright, overlay, 7, 23, 59, 75, 0.03f, 0xFF141D27);
            rect(quad, screenPose, fullBright, overlay, 18, 34, 48, 64, 0.04f, discCol);
            rect(quad, screenPose, fullBright, overlay, 29, 45, 37, 53, 0.05f, OLED_BG);
        }

        // Индикатор состояния (точка) в шапке левой секции
        rect(quad, screenPose, fullBright, overlay, 6, 6, 10, 10, 0.02f,
            isPlaying ? CYAN : (isPaused ? BRASS : DIM));
        if (hasAntenna) {
            // 3 мини-полоски уровня сигнала антенны
            rect(quad, screenPose, fullBright, overlay, 125, 10, 127, 12, 0.02f, CYAN);
            rect(quad, screenPose, fullBright, overlay, 129, 8, 131, 12, 0.02f, CYAN);
            rect(quad, screenPose, fullBright, overlay, 133, 5, 135, 12, 0.02f, isOnline ? CYAN : BRASS);
        }

        // Мини-эквалайзер под текстом справа от обложки
        for (int i = 0; i < 12; i++) {
            float wave = isPlaying
                ? (0.18f + 0.82f * (float) Math.abs(Math.sin(timeMs * 0.0058 + i * 0.85) * Math.cos(timeMs * 0.0031 + i * 0.4)))
                : 0.12f;
            float bh = 18.0f * wave;
            float bx = 66 + i * 5.7f;
            rect(quad, screenPose, fullBright, overlay, bx, 74 - bh, bx + 4.0f, 74, 0.02f, i >= 9 ? BRASS : CYAN);
        }

        // Широкий прогресс-бар внизу левой секции (x=6..135, y=94..99) — Vesper Peach #FFC799
        float barX0 = 6, barX1 = 135, barY0 = 94, barY1 = 99;
        rect(quad, screenPose, fullBright, overlay, barX0, barY0, barX1, barY1, 0.02f, CYAN_DIM);
        if (progress > 0.003f) {
            float fillEnd = barX0 + (barX1 - barX0) * progress;
            rect(quad, screenPose, fullBright, overlay, barX0, barY0, fillEnd, barY1, 0.04f, BRASS);
            rect(quad, screenPose, fullBright, overlay,
                Math.max(barX0, fillEnd - 2), barY0 - 1.5f, Math.min(barX1, fillEnd + 1.5f), barY1 + 1.5f,
                0.05f, WHITE);
        }

        // === ПРАВАЯ СЕКЦИЯ (146..280): чередующиеся строки списка очереди ===
        for (int i = 0; i < 5; i++) {
            float ry = 21 + i * 17.5f;
            rect(quad, screenPose, fullBright, overlay, 147, ry, SCREEN_W_PX - 5, ry + 15.0f, 0.02f,
                i == 0 ? 0xFF232323 : PANEL_ALT);
            if (i == 0 && !upNext.isEmpty()) {
                rect(quad, screenPose, fullBright, overlay, 147, ry, 149, ry + 15.0f, 0.03f, BRASS);
            }
        }

        // Обложка — entityCutout с хорошим Z-отступом (0.14f), чтобы исключить Z-fighting с фоном экрана
        if (cover != null) {
            VertexConsumer cov = buffers.getBuffer(RenderType.entityCutout(cover));
            texturedRect(cov, screenPose, fullBright, overlay, 7, 23, 59, 75, 0.14f);
        }

        // === ТЕКСТ ЛЕВОЙ И ПРАВОЙ СЕКЦИЙ ===
        Font font = Minecraft.getInstance().font;
        poses.pushPose();
        poses.translate(0, 0, 0.24f);

        // Шапка левой секции
        String modeLabel = isPlaying ? "PLAY" : (isPaused ? "PAUSE" : "READY");
        if (current != null) {
            modeLabel = modeLabel + " • " + current.source().toUpperCase(Locale.ROOT);
        }
        drawScaledText(font, poses, buffers, modeLabel, 14, 5.5f, 0.72f, isPlaying ? CYAN : BRASS, fullBright);

        if (current != null) {
            // Безопасный отступ 4px правее рамки обложки (обложка кончается на x=60 → текст с x=64)
            float textX = 64.0f;
            float availScreenPx = 135.0f - textX - 2.0f; // 69px
            int titleMaxFontPx = Math.max(30, (int) Math.floor(availScreenPx / 0.78f));
            String titleScroll = marqueeText(font, current.title(), titleMaxFontPx, timeMs, 0);
            drawScaledText(font, poses, buffers, titleScroll, textX, 24, 0.78f, WHITE, fullBright);

            String artistRaw = current.artist().isBlank() ? current.source().toUpperCase(Locale.ROOT) : current.artist();
            int artistMaxFontPx = Math.max(30, (int) Math.floor(availScreenPx / 0.68f));
            String artistScroll = marqueeText(font, artistRaw, artistMaxFontPx, timeMs, 1);
            drawScaledText(font, poses, buffers, artistScroll, textX, 36, 0.68f, MUTED, fullBright);

            String posBadge = totalTracks > 0 ? ("#" + currentTrackNum + " / " + totalTracks) : "#1";
            drawScaledText(font, poses, buffers, posBadge, 6, 82, 0.68f, BRASS, fullBright);

            String clock = formatTime(elapsedSec) + " / " + formatTime(totalSec);
            float clockW = font.width(clock) * 0.68f;
            drawScaledText(font, poses, buffers, clock, 135 - clockW, 82, 0.68f, MUTED, fullBright);
        } else {
            drawScaledText(font, poses, buffers, "CUSTOM DISCS", 66, 28, 0.78f, BRASS, fullBright);
            drawScaledText(font, poses, buffers, hasAntenna ? "ONLINE READY" : "NO DISC", 66, 42, 0.68f, MUTED, fullBright);
            drawScaledText(font, poses, buffers, "0:00 / 0:00", 6, 82, 0.68f, DIM, fullBright);
        }

        // Шапка правой секции: ОЧЕРЕДЬ (UP NEXT)
        drawScaledText(font, poses, buffers, "UP NEXT", 149, 5.5f, 0.75f, BRASS, fullBright);
        if (totalTracks > 0) {
            String qCount = currentTrackNum + "/" + totalTracks;
            float qw = font.width(qCount) * 0.68f;
            drawScaledText(font, poses, buffers, qCount, SCREEN_W_PX - 6 - qw, 5.5f, 0.68f, MUTED, fullBright);
        }

        // Список следующих треков с абсолютной нумерацией от начала очереди и прокруткой длинных названий!
        if (upNext.isEmpty()) {
            drawScaledText(font, poses, buffers, "Очередь пуста", 178, 56, 0.72f, DIM, fullBright);
        } else {
            float textScale = 0.72f;
            for (int i = 0; i < Math.min(5, upNext.size()); i++) {
                RecordPlayerBlockEntity.QueueEntry entry = upNext.get(i);
                float ry = 24.5f + i * 17.5f;
                String numStr = entry.number() + ".";
                int numColor = i == 0 ? CYAN : BRASS;
                int titleColor = i == 0 ? WHITE : MUTED;

                drawScaledText(font, poses, buffers, numStr, 152, ry, textScale, numColor, fullBright);
                float numOffset = Math.max(18.0f, font.width(numStr) * textScale + 4.0f);
                int availFontPx = Math.max(40, Math.round((SCREEN_W_PX - 8 - (152 + numOffset)) / textScale));
                String scrolled = marqueeText(font, entry.title(), availFontPx, timeMs, i + 2);
                drawScaledText(font, poses, buffers, scrolled, 152 + numOffset, ry, textScale, titleColor, fullBright);
            }
        }
        poses.popPose();

        poses.popPose(); // screenPose
    }

    /**
     * Плавная горизонтальная прокрутка (marquee) длинного текста без обрезки многоточием:
     * держит паузу в начале, затем плавно прокручивает строку по кругу в пределах maxFontPx.
     */
    public static String marqueeText(Font font, String text, int maxFontPx, long timeMs, int seed) {
        if (text == null || text.isEmpty()) return "";
        if (font.width(text) <= maxFontPx) return text;

        String separator = "   •   ";
        int cycleChars = text.length() + separator.length();
        // ~2.5с пауза на первом символе (начало строки всегда видно полностью), затем ~180мс на символ
        int pauseSteps = 14;
        long totalSteps = cycleChars + pauseSteps;
        long step = ((timeMs / 180L) + seed * 3L) % totalSteps;
        int charOffset = step < pauseSteps ? 0 : (int) (step - pauseSteps);
        if (charOffset >= cycleChars) charOffset = 0;

        if (charOffset == 0) {
            return font.plainSubstrByWidth(text, maxFontPx);
        }
        String loop = text + separator + text;
        String shifted = loop.substring(charOffset);
        return font.plainSubstrByWidth(shifted, maxFontPx);
    }

    private static String formatTime(int sec) {
        int s = Math.max(0, sec);
        int rem = s % 60;
        return (s / 60) + (rem < 10 ? ":0" : ":") + rem;
    }

    /**
     * 3D-антенна в стиле ретро-модерн станции: стоит плотно на верхнем торце
     * тонкого центрального монитора UPPER_RIGHT (z = 8.1/16, y = 1.925).
     */
    private static void renderRetroAntenna(PoseStack.Pose pose, MultiBufferSource buffers,
                                           int light, int overlay, boolean streamingActive) {
        VertexConsumer solid = buffers.getBuffer(RenderType.entitySolid(whiteTexture));
        // Верхняя грань тонкого монитора: y = 1 + 14.8/16 = 1.925, z = 6.4..9.6/16 (центр 8.0/16)
        float cx = -11.5f / 16.0f;
        float cz = 8.0f / 16.0f;
        float baseY = 1.0f + 14.6f / 16.0f;

        // 1. Тёмно-графитовый зажим-постамент, охватывающий верхнюю кромку монитора
        drawBox(solid, pose, light, overlay, cx - 2.0f / 16f, baseY, cz - 1.5f / 16f,
            cx + 2.0f / 16f, baseY + 0.06f, cz + 1.5f / 16f, 0xFF3A3840);
        // 2. Медно-латунное зажимное кольцо
        drawBox(solid, pose, light, overlay, cx - 1.25f / 16f, baseY + 0.06f, cz - 1.25f / 16f,
            cx + 1.25f / 16f, baseY + 0.11f, cz + 1.25f / 16f, 0xFFC8924C);
        // 3. Нижняя секция мачты из тёмной стали
        drawBox(solid, pose, light, overlay, cx - 0.6f / 16f, baseY + 0.11f, cz - 0.6f / 16f,
            cx + 0.6f / 16f, baseY + 0.31f, cz + 0.6f / 16f, 0xFF5A5964);
        // 4. Среднее латунное кольцо-муфта
        drawBox(solid, pose, light, overlay, cx - 0.95f / 16f, baseY + 0.30f, cz - 0.95f / 16f,
            cx + 0.95f / 16f, baseY + 0.34f, cz + 0.95f / 16f, 0xFFE0B45C);
        // 5. Верхняя тонкая телескопическая секция
        drawBox(solid, pose, light, overlay, cx - 0.42f / 16f, baseY + 0.34f, cz - 0.42f / 16f,
            cx + 0.42f / 16f, baseY + 0.54f, cz + 0.42f / 16f, 0xFF8C8D98);
        // 6. Горизонтальный диполь (перекладина + медные наконечники)
        drawBox(solid, pose, light, overlay, cx - 3.4f / 16f, baseY + 0.42f, cz - 0.35f / 16f,
            cx + 3.4f / 16f, baseY + 0.46f, cz + 0.35f / 16f, 0xFF54535E);
        drawBox(solid, pose, light, overlay, cx - 3.9f / 16f, baseY + 0.40f, cz - 0.55f / 16f,
            cx - 3.3f / 16f, baseY + 0.50f, cz + 0.55f / 16f, 0xFFD49D56);
        drawBox(solid, pose, light, overlay, cx + 3.3f / 16f, baseY + 0.40f, cz - 0.55f / 16f,
            cx + 3.9f / 16f, baseY + 0.50f, cz + 0.55f / 16f, 0xFFD49D56);
        // 7. Светящийся бирюзовый/латунный маячок-приёмник на вершине
        int beaconColor = streamingActive ? CYAN : BRASS;
        drawBox(solid, pose, LightTexture.FULL_BRIGHT, overlay, cx - 0.72f / 16f, baseY + 0.54f, cz - 0.72f / 16f,
            cx + 0.72f / 16f, baseY + 0.61f, cz + 0.72f / 16f, beaconColor);
    }

    private static void drawScaledText(Font font, PoseStack poses, MultiBufferSource buffers,
                                       String text, float x, float y, float scale, int color, int light) {
        if (text == null || text.isEmpty()) return;
        poses.pushPose();
        poses.translate(x, y, 0.0f);
        poses.scale(scale, scale, 1.0f);
        font.drawInBatch(text, 0, 0, color, false, poses.last().pose(), buffers, Font.DisplayMode.NORMAL, 0, light);
        poses.popPose();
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
