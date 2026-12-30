package com.customdiscs.ui;

import com.customdiscs.audio.AudioExecutors;
import com.customdiscs.audio.CoverArt;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.network.DiscNetworking;
import com.mojang.blaze3d.platform.NativeImage;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import javax.imageio.ImageIO;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Кэш обложек для 3D OLED-экрана музыкальной станции. Поддерживает как
 * кэшированные VKRA-файлы пластинок, так и прямую загрузку BufferedImage
 * из памяти для мгновенного онлайн-стриминга.
 */
public final class RecordPlayerCoverTextures {
    private static final Map<String, ResourceLocation> COVERS = new HashMap<>();
    private static final Set<String> REQUESTED = new HashSet<>();
    private static final Set<String> LOADING = new HashSet<>();
    private static final Set<String> NO_COVER = new HashSet<>();

    private RecordPlayerCoverTextures() {}

    public static void clear() {
        var manager = Minecraft.getInstance().getTextureManager();
        for (ResourceLocation id : COVERS.values()) manager.release(id);
        COVERS.clear();
        REQUESTED.clear();
        LOADING.clear();
        NO_COVER.clear();
    }

    public static void onCacheUpdated(String sha256) {
        if (sha256 == null || sha256.isEmpty()) return;
        REQUESTED.remove(sha256);
        LOADING.remove(sha256);
        NO_COVER.remove(sha256);
        ResourceLocation old = COVERS.remove(sha256);
        if (old != null) Minecraft.getInstance().getTextureManager().release(old);
    }

    /** Регистрирует обложку онлайн-трека напрямую на render thread из BufferedImage. */
    public static void registerMemoryCover(String key, BufferedImage square) {
        if (key == null || key.isBlank() || square == null) return;
        NativeImage image = toNativeImage(square, 256);
        Minecraft.getInstance().execute(() -> {
            NO_COVER.remove(key);
            REQUESTED.remove(key);
            LOADING.remove(key);
            ResourceLocation old = COVERS.remove(key);
            if (old != null) Minecraft.getInstance().getTextureManager().release(old);
            ResourceLocation id = Minecraft.getInstance().getTextureManager()
                .register("customdiscs_record_player_cover", new DynamicTexture(image));
            COVERS.put(key, id);
        });
    }

    public static ResourceLocation coverFor(DiscTrackData data) {
        if (data == null || data.sha256() == null || data.sha256().isBlank()) return null;
        String hash = data.sha256();
        ResourceLocation hit = COVERS.get(hash);
        if (hit != null) return hit;
        if (NO_COVER.contains(hash) || REQUESTED.contains(hash) || LOADING.contains(hash)) return null;

        var cached = DiscCacheManager.clientCache().touchAndGet(hash);
        if (cached.isPresent()) {
            // Декодируем обложку вне Render thread, чтобы не было микрофризов при открытии трека
            if (LOADING.add(hash)) {
                Path path = cached.get();
                AudioExecutors.IO_EXECUTOR.submit(() -> {
                    NativeImage image = decodeCoverImage(path);
                    Minecraft.getInstance().execute(() -> {
                        LOADING.remove(hash);
                        if (image == null) {
                            NO_COVER.add(hash);
                            return;
                        }
                        ResourceLocation old = COVERS.remove(hash);
                        if (old != null) Minecraft.getInstance().getTextureManager().release(old);
                        ResourceLocation id = Minecraft.getInstance().getTextureManager()
                            .register("customdiscs_record_player_cover", new DynamicTexture(image));
                        COVERS.put(hash, id);
                    });
                });
            }
            return null;
        }

        if (hash.length() == 64 && !hash.startsWith("stream:")) {
            if (REQUESTED.add(hash) && Minecraft.getInstance().getConnection() != null) {
                ClientPlayNetworking.send(new DiscNetworking.RequestAudioC2S(hash));
            }
        }
        return null;
    }

    private static NativeImage toNativeImage(BufferedImage decoded, int maxSide) {
        int side = Math.clamp(Math.min(Math.min(decoded.getWidth(), decoded.getHeight()), maxSide), 1, maxSide);
        BufferedImage scaled = decoded;
        if (decoded.getWidth() != side || decoded.getHeight() != side) {
            scaled = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
            var graphics = scaled.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    decoded.getWidth() > side
                        ? RenderingHints.VALUE_INTERPOLATION_BICUBIC
                        : RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
                graphics.drawImage(decoded, 0, 0, side, side, null);
            } finally {
                graphics.dispose();
            }
        }
        NativeImage image = new NativeImage(side, side, false);
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                int argb = scaled.getRGB(x, y);
                int r = (argb >> 16) & 255;
                int g = (argb >> 8) & 255;
                int b = argb & 255;
                image.setPixelRGBA(x, y, 0xFF000000 | (b << 16) | (g << 8) | r);
            }
        }
        return image;
    }

    private static NativeImage decodeCoverImage(Path path) {
        try (var raf = new RandomAccessFile(path.toFile(), "r")) {
            CoverArt.HiResImage hiRes = CoverArt.readHiRes(raf);
            if (hiRes != null) {
                BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(hiRes.jpegBytes()));
                if (decoded != null) {
                    return toNativeImage(decoded, Math.min(hiRes.srcSide(), 256));
                }
            }

            byte[] rgb = CoverArt.readFooter(raf);
            if (rgb == null || rgb.length != CoverArt.SIDE * CoverArt.SIDE * 3) return null;
            int side = CoverArt.SIDE;
            NativeImage image = new NativeImage(side, side, false);
            for (int y = 0; y < side; y++) {
                for (int x = 0; x < side; x++) {
                    int p = (y * side + x) * 3;
                    int r = rgb[p] & 255;
                    int g = rgb[p + 1] & 255;
                    int b = rgb[p + 2] & 255;
                    image.setPixelRGBA(x, y, 0xFF000000 | (b << 16) | (g << 8) | r);
                }
            }
            return image;
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }
}
