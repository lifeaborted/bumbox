package com.customdiscs.ui;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.audio.CoverArt;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.network.DiscNetworking;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.*;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.*;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.*;

import javax.imageio.ImageIO;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.*;
import java.util.*;

public final class CoverRenderer {
    private record TexEntry(ResourceLocation id, int res) {}

    private static final Map<String, TexEntry> textures = new LinkedHashMap<>(64, 0.75f, true);
    private static final Set<String> noHiRes = new HashSet<>();
    private static final Set<String> requestedHashes = new HashSet<>();
    private static final Set<String> requestedTrackArt = new HashSet<>();
    private static final Set<String> noTrackArt = new HashSet<>();

    public static void clear() {
        var manager = Minecraft.getInstance().getTextureManager();
        textures.values().forEach(t -> manager.release(t.id));
        textures.clear();
        noHiRes.clear();
        requestedHashes.clear();
        requestedTrackArt.clear();
        noTrackArt.clear();
    }

    public static void onCacheUpdated(String sha256) {
        if (sha256 == null || sha256.isEmpty()) return;
        noHiRes.removeIf(k -> k.startsWith(sha256 + "@"));
        requestedHashes.remove(sha256);
        requestedTrackArt.remove(sha256);
        noTrackArt.remove(sha256);
        TexEntry oldTrackTexture = textures.remove("track:" + sha256);
        if (oldTrackTexture != null) {
            Minecraft.getInstance().getTextureManager().release(oldTrackTexture.id);
        }
    }

    private static void cachePut(String key, TexEntry entry) {
        var manager = Minecraft.getInstance().getTextureManager();
        if (textures.size() >= 128) {
            var oldest = textures.keySet().iterator().next();
            manager.release(textures.remove(oldest).id);
        }
        textures.put(key, entry);
    }

    private static TexEntry baseTexture(String art) {
        String key = "base:" + art;
        var hit = textures.get(key);
        if (hit != null) return hit;

        NativeImage image = new NativeImage(64, 64, false);
        byte[] rgb = null;
        int label = 0xff405e;
        try {
            if (art.length() == 16384) rgb = Base64.getDecoder().decode(art);
            else if (art.startsWith("#")) label = Integer.parseInt(art.substring(1), 16);
        } catch (IllegalArgumentException ignored) {}
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) {
                int p = (y * 64 + x) * 3;
                int c;
                if (rgb != null && rgb.length == 12288) {
                    c = ((rgb[p] & 255) << 16) | ((rgb[p + 1] & 255) << 8) | (rgb[p + 2] & 255);
                } else {
                    int r = (int) Math.hypot(x - 31.5, y - 31.5);
                    c = r < 2 ? 0x101525 : r < 10 ? label : r < 29 ? (r % 3 == 0 ? 0x293449 : 0x101525) : 0x49e1d7;
                }
                image.setPixelRGBA(x, y, 0xff000000 | ((c & 255) << 16) | (c & 0xff00) | ((c >> 16) & 255));
            }
        }
        var id = Minecraft.getInstance().getTextureManager().register("customdiscs_cover", new DynamicTexture(image));
        var entry = new TexEntry(id, 64);
        cachePut(key, entry);
        return entry;
    }

    /**
     * Возвращает настоящую обложку трека из аудиокэша (hi-res JPEG или 64×64
     * RGB-футер). В отличие от {@link #baseTexture(String)}, не подставляет
     * декоративную пластинку: {@code null} означает, что обложки нет и на
     * вертикальной панели бумбокса должно быть только стекло.
     */
    public static ResourceLocation trackCoverTexture(DiscTrackData data) {
        if (data == null || data.sha256() == null || data.sha256().isBlank()) return null;
        String hash = data.sha256();
        String key = "track:" + hash;
        TexEntry hit = textures.get(key);
        if (hit != null) return hit.id;
        if (noTrackArt.contains(hash) || requestedTrackArt.contains(hash)) return null;

        var cached = DiscCacheManager.clientCache().touchAndGet(hash);
        if (cached.isPresent()) {
            TexEntry loaded = readTrackTexture(cached.get());
            if (loaded == null) {
                noTrackArt.add(hash);
                return null;
            }
            cachePut(key, loaded);
            return loaded.id;
        }

        if (hash.length() != 64) {
            noTrackArt.add(hash);
            return null;
        }
        if (requestedTrackArt.add(hash)
            && Minecraft.getInstance().getConnection() != null) {
            // В мультиплеере подтягиваем файл, чтобы показать обложку на земле.
            ClientPlayNetworking.send(new DiscNetworking.RequestAudioC2S(hash));
        }
        return null;
    }

    private static TexEntry readTrackTexture(java.nio.file.Path path) {
        try (var raf = new RandomAccessFile(path.toFile(), "r")) {
            CoverArt.HiResImage hiRes = CoverArt.readHiRes(raf);
            if (hiRes != null) {
                try {
                    BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(hiRes.jpegBytes()));
                    if (decoded != null) {
                        int side = Math.clamp(Math.min(hiRes.srcSide(), 256), 1, 256);
                        BufferedImage scaled = decoded;
                        if (decoded.getWidth() != side || decoded.getHeight() != side) {
                            scaled = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
                            var g = scaled.createGraphics();
                            try {
                                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                                    decoded.getWidth() > side
                                        ? RenderingHints.VALUE_INTERPOLATION_BICUBIC
                                        : RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                                g.setRenderingHint(RenderingHints.KEY_RENDERING,
                                    RenderingHints.VALUE_RENDER_QUALITY);
                                g.drawImage(decoded, 0, 0, side, side, null);
                            } finally {
                                g.dispose();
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
                        var id = Minecraft.getInstance().getTextureManager()
                            .register("customdiscs_boombox_cover", new DynamicTexture(image));
                        return new TexEntry(id, side);
                    }
                } catch (IOException | RuntimeException ignored) {}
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
            var id = Minecraft.getInstance().getTextureManager()
                .register("customdiscs_boombox_cover", new DynamicTexture(image));
            return new TexEntry(id, side);
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    /** Возвращает текстуру обложки с пропорциональным разрешением, не превышающим исходное изображение. */
    private static TexEntry wallTexture(String art, String hash, int sizeBlocks) {
        if (hash == null || hash.isEmpty()) {
            return baseTexture(art);
        }
        String reqKey = hash + "@" + sizeBlocks;
        var hit = textures.get(reqKey);
        if (hit != null) return hit;

        if (!noHiRes.contains(reqKey)) {
            var cachedPath = DiscCacheManager.clientCache().touchAndGet(hash);
            if (cachedPath.isPresent()) {
                try (var raf = new RandomAccessFile(cachedPath.get().toFile(), "r")) {
                    CoverArt.HiResImage hiRes = CoverArt.readHiRes(raf);
                    if (hiRes != null) {
                        int targetSide = Math.clamp(
                            Math.min(sizeBlocks * CoverArt.SIDE, hiRes.srcSide()),
                            1,
                            CoverArt.MAX_HI_RES_SIDE
                        );
                        String resKey = hash + ":" + targetSide;
                        var existingRes = textures.get(resKey);
                        if (existingRes != null) {
                            textures.put(reqKey, existingRes);
                            return existingRes;
                        }
                        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(hiRes.jpegBytes()));
                        if (decoded != null) {
                            BufferedImage scaled = decoded;
                            if (decoded.getWidth() != targetSide || decoded.getHeight() != targetSide) {
                                scaled = new BufferedImage(targetSide, targetSide, BufferedImage.TYPE_INT_RGB);
                                var g = scaled.createGraphics();
                                try {
                                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                                        decoded.getWidth() > targetSide
                                            ? RenderingHints.VALUE_INTERPOLATION_BICUBIC
                                            : RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                                    g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                                    g.drawImage(decoded, 0, 0, targetSide, targetSide, null);
                                } finally {
                                    g.dispose();
                                }
                            }
                            NativeImage img = new NativeImage(targetSide, targetSide, false);
                            for (int y = 0; y < targetSide; y++) {
                                for (int x = 0; x < targetSide; x++) {
                                    int argb = scaled.getRGB(x, y);
                                    int r = (argb >> 16) & 255;
                                    int g = (argb >> 8) & 255;
                                    int b = argb & 255;
                                    img.setPixelRGBA(x, y, 0xFF000000 | (b << 16) | (g << 8) | r);
                                }
                            }
                            var id = Minecraft.getInstance().getTextureManager()
                                .register("customdiscs_cover_hi", new DynamicTexture(img));
                            var entry = new TexEntry(id, targetSide);
                            cachePut(resKey, entry);
                            cachePut(reqKey, entry);
                            return entry;
                        }
                    }
                } catch (IOException | RuntimeException ignored) {}
                noHiRes.add(reqKey);
            } else if (sizeBlocks >= 2 && requestedHashes.add(hash)) {
                // В мультиплеере подгружаем исходный файл для hi-res обложки на фоне
                if (Minecraft.getInstance().getConnection() != null) {
                    ClientPlayNetworking.send(new DiscNetworking.RequestAudioC2S(hash));
                }
            }
        }
        return baseTexture(art);
    }

    public static void render(ItemStack stack, ItemDisplayContext mode, PoseStack poses,
                              MultiBufferSource buffers, int light, int overlay) {
        var entry = baseTexture(stack.getOrDefault(CustomDiscsMod.COVER_IMAGE, ""));
        // В ItemFrameRenderer ось +Z направлена ВНУТРЬ стены, а грань рамки находится на z = 0.5 после translate(-0.5).
        // Выносим обложку вперёд к зрителю (-Z), чтобы она лежала на внешней стороне рамки и не уходила в блок.
        boolean framed = mode == ItemDisplayContext.FIXED;
        float front = framed ? 0.5f - 1f / 256f : 0.5f + 1f / 32f;
        float back = framed ? front - 1f / 32f : 0.5f - 1f / 32f;
        drawQuadBox(entry, back, front, poses, buffers, light, overlay);
    }

    public static void renderWall(ItemStack stack, int sizeBlocks, PoseStack poses,
                                  MultiBufferSource buffers, int light, int overlay) {
        String art = stack.getOrDefault(CustomDiscsMod.COVER_IMAGE, "");
        String hash = stack.getOrDefault(CustomDiscsMod.COVER_HASH, "");
        var entry = wallTexture(art, hash, sizeBlocks);
        drawQuadBox(entry, 0.5f - 1f / 32f, 0.5f + 1f / 32f, poses, buffers, light, overlay);
    }

    private static void drawQuadBox(TexEntry entry, float back, float front, PoseStack poses,
                                    MultiBufferSource buffers, int light, int overlay) {
        var out = buffers.getBuffer(RenderType.entityCutout(entry.id));
        var pose = poses.last();
        int res = entry.res;
        float edgeMin = 0.5f / res;
        float edgeMax = (res - 0.5f) / res;

        for (int face = 0; face < 6; face++) {
            for (int i = 0; i < 4; i++) {
                float u = (i == 1 || i == 2) ? 1 : 0;
                float v = i >= 2 ? 1 : 0;
                float x = u, y = v, z = front, nx = 0, ny = 0, nz = 0;
                float tx = u, ty = 1 - v;
                int tint = 0xffffffff;
                switch (face) {
                    case 0 -> nz = 1;
                    case 1 -> { x = 1 - u; z = back; nz = -1; }
                    case 2, 3 -> {
                        boolean right = face == 2;
                        x = right ? 1 : 0;
                        z = (right == (u == 0)) ? front : back;
                        nx = right ? 1 : -1;
                        tx = right ? edgeMax : edgeMin;
                        tint = 0xffb0b0b0;
                    }
                    case 4, 5 -> {
                        boolean top = face == 4;
                        y = top ? 1 : 0;
                        z = (top == (v == 0)) ? front : back;
                        ny = top ? 1 : -1;
                        ty = top ? edgeMin : edgeMax;
                        tint = top ? 0xffdddddd : 0xff888888;
                    }
                }
                out.addVertex(pose, x, y, z).setColor(tint).setUv(tx, ty)
                    .setOverlay(overlay).setLight(light).setNormal(pose, nx, ny, nz);
            }
        }
    }
}
