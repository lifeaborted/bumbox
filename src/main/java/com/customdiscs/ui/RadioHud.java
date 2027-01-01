package com.customdiscs.ui;

import com.customdiscs.audio.BoomboxAudioStream;
import com.customdiscs.audio.BoomboxSoundInstance;
import com.customdiscs.audio.CoverArt;
import com.customdiscs.audio.CustomDiscSoundInstance;
import com.customdiscs.data.DiscTrackData;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.*;
import net.minecraft.client.gui.*;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

public final class RadioHud {
    private static final int CYAN = ModUiTheme.ACCENT, RED = ModUiTheme.LIVE, INK = 0xFF0B0D11,
        WHITE = ModUiTheme.TEXT, MUTED = ModUiTheme.MUTED, PANEL = 0xEE1A1C22;
    private static final ResourceLocation ART = ResourceLocation.fromNamespaceAndPath("customdiscs", "radio_cover");

    private record Song(
        DiscTrackData data,
        SoundInstance sound,
        long offset,
        BlockPos pos,
        Supplier<byte[]> coverSupplier,
        BiConsumer<Double, float[]> spectrumConsumer,
        BooleanSupplier readySupplier,
        BooleanSupplier pausedSupplier
    ) {}

    private static final Map<BlockPos, Song> songs = new LinkedHashMap<>();
    private static Song boomboxSong;
    private static final Map<Song, Double> started = new IdentityHashMap<>();
    private static final Map<Song, Double> pausedAt = new IdentityHashMap<>();
    private static final Map<Song, Double> pausedTotal = new IdentityHashMap<>();
    private static Song current;
    private static boolean textured;
    private static final float[] bars = new float[24];
    private static long sampleAt;
    private static double opened;

    public static void start(BlockPos pos, DiscTrackData data, CustomDiscSoundInstance sound, long offset) {
        songs.put(pos, new Song(
            data,
            sound,
            offset,
            pos,
            () -> sound.decoded() == null ? null : sound.decoded().cover(),
            (time, dst) -> {
                if (sound.decoded() != null) sound.decoded().spectrum(time, dst);
            },
            () -> sound.decoded() != null,
            () -> false
        ));
    }

    public static void startBoombox(DiscTrackData data, BoomboxSoundInstance sound, long offset) {
        stopBoombox();
        boomboxSong = new Song(
            data,
            sound,
            offset,
            null,
            () -> {
                BoomboxAudioStream stream = sound.decoded();
                return stream == null ? null : stream.cover();
            },
            (time, dst) -> {
                BoomboxAudioStream stream = sound.decoded();
                if (stream != null) stream.spectrum(time, dst);
            },
            () -> sound.decoded() != null,
            sound::isPaused
        );
    }

    public static void stop(BlockPos pos) {
        Song old = songs.remove(pos);
        forgetSong(old);
    }

    public static void stopBoombox() {
        Song old = boomboxSong;
        boomboxSong = null;
        forgetSong(old);
    }

    private static void forgetSong(Song old) {
        if (old == null) return;
        started.remove(old);
        pausedAt.remove(old);
        pausedTotal.remove(old);
        if (old == current) select(null, 0);
    }

    public static void clear() {
        songs.clear();
        boomboxSong = null;
        started.clear();
        pausedAt.clear();
        pausedTotal.clear();
        select(null, 0);
    }

    private static void select(Song next, double now) {
        if (textured) Minecraft.getInstance().getTextureManager().release(ART);
        textured = false;
        current = next;
        opened = now;
        sampleAt = -1;
        Arrays.fill(bars, 0);
        if (next == null) return;
        byte[] rgb = next.coverSupplier().get();
        if (rgb == null) return;
        int n = CoverArt.SIDE;
        NativeImage image = new NativeImage(n, n, false);
        for (int i = 0; i < n * n; i++) {
            int p = i * 3;
            image.setPixelRGBA(i % n, i / n,
                0xff000000 | (rgb[p] & 255) | ((rgb[p + 1] & 255) << 8) | ((rgb[p + 2] & 255) << 16));
        }
        Minecraft.getInstance().getTextureManager().register(ART, new DynamicTexture(image));
        textured = true;
    }

    private static double effectiveTime(Song song, double now) {
        double start = started.computeIfAbsent(song, k -> now);
        boolean paused = song.pausedSupplier().getAsBoolean();
        double acc = pausedTotal.getOrDefault(song, 0.0);
        Double pStart = pausedAt.get(song);
        if (paused) {
            if (pStart == null) {
                pStart = now;
                pausedAt.put(song, pStart);
            }
            return Math.max(0.0, pStart - start - acc + song.offset()) / 20.0;
        }
        if (pStart != null) {
            acc += Math.max(0.0, now - pStart);
            pausedTotal.put(song, acc);
            pausedAt.remove(song);
        }
        return Math.max(0.0, now - start - acc + song.offset()) / 20.0;
    }

    public static void render(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || (songs.isEmpty() && boomboxSong == null)) return;
        long hudStart = com.customdiscs.audio.PerfMonitor.start();
        double now = mc.level.getGameTime() + delta.getGameTimeDeltaPartialTick(false);
        Song next = null;
        double closest = Double.MAX_VALUE;

        if (boomboxSong != null && boomboxSong.readySupplier().getAsBoolean()
            && mc.getSoundManager().isActive(boomboxSong.sound())) {
            started.putIfAbsent(boomboxSong, now);
            next = boomboxSong;
            closest = 0.0;
        }
        for (var entry : songs.entrySet()) {
            Song s = entry.getValue();
            if (!s.readySupplier().getAsBoolean() || !mc.getSoundManager().isActive(s.sound())) continue;
            started.putIfAbsent(s, now);
            double distance = entry.getKey().distToCenterSqr(mc.player.position());
            if (distance < closest) {
                closest = distance;
                next = s;
            }
        }
        if (next != current) select(next, now);
        if (current == null || mc.options.hideGui || mc.getDebugOverlay().showDebugScreen()) return;

        // Если обложка онлайн-трека догрузилась в фоне чуть позже старта звука — подхватываем сразу
        if (!textured) {
            byte[] lateRgb = current.coverSupplier().get();
            if (lateRgb != null && lateRgb.length == CoverArt.SIDE * CoverArt.SIDE * 3) {
                int n = CoverArt.SIDE;
                NativeImage image = new NativeImage(n, n, false);
                for (int i = 0; i < n * n; i++) {
                    int p = i * 3;
                    image.setPixelRGBA(i % n, i / n,
                        0xff000000 | (lateRgb[p] & 255) | ((lateRgb[p + 1] & 255) << 8) | ((lateRgb[p + 2] & 255) << 16));
                }
                Minecraft.getInstance().getTextureManager().register(ART, new DynamicTexture(image));
                textured = true;
            }
        }

        var d = current.data();
        double age = Math.max(0, now - opened) / 20.0;
        boolean paused = current.pausedSupplier().getAsBoolean();
        double time = effectiveTime(current, now);
        int total = Math.max(1, d.durationSec());
        if (time >= total) return;
        if (!paused && (long) (time * 15) != sampleAt) {
            sampleAt = (long) (time * 15);
            current.spectrumConsumer().accept(time, bars);
        } else if (paused) {
            Arrays.fill(bars, 0.0f);
        }

        Font f = mc.font;
        int width = g.guiWidth(), height = g.guiHeight();
        int right = width - 7, top = mc.player.getActiveEffects().isEmpty() ? 7 : 58;
        String name = clip(f, d.displayName(), Math.min(190, width / 2 - 18));
        int left = right - f.width(name) - 22;
        ModUiTheme.drawPanel(g, left - 2, top - 1, right - left + 3, 17);
        g.fill(right - 2, top, right, top + 14, RED);
        for (int i = 0; i < 5; i++) {
            int u = left + 3 + 3 * i;
            int h = 1 + Math.round(8 * bars[i * 4]);
            g.fill(u, top + 12 - h, u + 2, top + 12, CYAN);
        }
        g.drawString(f, name, left + 19, top + 4, WHITE, false);
        g.fill(left, top + 14, left + (int) ((right - left) * time / total), top + 15, CYAN);

        if (age >= 7 || height < 165) return;
        double t = Math.min(1, Math.min(age / .35, (7 - age) / .4));
        int x = 8 - (int) (205 * Math.pow(1 - t, 3)), y = Math.max(top + 19, height / 2 - 45);
        if (y + 77 > height - 34) y = height - 111;
        int end = x + 190;
        ModUiTheme.drawPanel(g, x, y, 190, 76);
        g.fill(x + 1, y + 1, x + 3, y + 75, paused ? ModUiTheme.BRASS : CYAN);
        g.fill(x + 3, y + 1, x + 100, y + 13, ModUiTheme.WELL_BG);
        g.drawString(f, paused ? "II ПАУЗА" : "▶  ЭФИР", x + 8, y + 3, paused ? ModUiTheme.BRASS : CYAN, false);
        String source = d.source().toUpperCase(Locale.ROOT);
        g.drawString(f, clip(f, source, 68), x + 108, y + 3, ModUiTheme.BRASS, false);
        int a = x + 8, b = y + 19;
        ModUiTheme.drawWell(g, a - 1, b - 1, 50, 50);
        if (textured) g.blit(ART, a, b, 48, 48, 0, 0, 64, 64, 64, 64);
        else vinyl(g, a, b, d.labelColor());
        int tx = x + 63;
        g.drawString(f, clip(f, d.title(), 118), tx, y + 19, WHITE, false);
        g.drawString(f, clip(f, d.artist().isBlank() ? "Неизвестный артист" : d.artist(), 118), tx, y + 31, MUTED, false);
        for (int i = 0; i < bars.length; i++) {
            int u = tx + i * 5, h = 1 + Math.round(11 * bars[i]);
            g.fill(u, y + 54 - h, u + 3, y + 54, i >= 19 ? RED : CYAN);
        }
        String clock = stamp((int) time) + " / " + stamp(total);
        if (!paused && sampleAt % 15 < 10) g.fill(tx, y + 60, tx + 4, y + 64, RED);
        g.drawString(f, clock, end - 10 - f.width(clock), y + 59, MUTED, false);
        g.fill(a, y + 70, end - 10, y + 72, 0xff243745);
        g.fill(a, y + 70, a + (int) (172 * time / total), y + 72, CYAN);
        com.customdiscs.audio.PerfMonitor.check("radio-hud-render", hudStart, 3.0, "");
    }

    private static String stamp(int s) { return s / 60 + ":" + (s % 60 < 10 ? "0" : "") + s % 60; }

    private static String clip(Font f, String s, int w) {
        return f.width(s) <= w ? s : f.plainSubstrByWidth(s, Math.max(0, w - f.width("…"))) + "…";
    }

    private static void vinyl(GuiGraphics g, int x, int y, int color) {
        g.fill(x, y, x + 48, y + 48, 0xff192838);
        for (int r = 22; r > 0; r -= 2) {
            int c = r <= 2 ? INK : r <= 8 ? color | 0xff000000 : r % 4 == 0 ? 0xff25384b : INK;
            for (int i = -r; i <= r; i++) {
                int w = (int) Math.sqrt(r * r - i * i);
                g.fill(x + 24 - w, y + 24 + i, x + 25 + w, y + 25 + i, c);
            }
        }
    }
}
