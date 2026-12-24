package com.customdiscs.audio;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Iterator;
import javax.imageio.*;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

public final class CoverArt {
    public static final int SIDE = 64;
    public static final int MAX_HI_RES_SIDE = 1024;
    public static final int MAX_HI_RES_BYTES = 512 * 1024;
    private static final int HI_META_BYTES = 16; // int srcSide + int len + long HI_TAG
    static final int SIZE = SIDE * SIDE * 3 + 8;
    private static final long TAG = 0x434456494E594C31L;
    private static final long HI_TAG = 0x4344434F56484931L;
    private static final HttpClient CLIENT = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(3)).build();

    public record HiResImage(int srcSide, byte[] jpegBytes) {}

    public static byte[] attach(byte[] audio, String url) throws InterruptedException {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            if (!"https".equals(uri.getScheme()) || host == null ||
                !(host.equals("i.ytimg.com") || host.endsWith(".sndcdn.com") ||
                  host.endsWith(".yandex.net") || host.endsWith(".userapi.com") ||
                  host.endsWith(".vk.com") || host.endsWith(".vkuseraudio.net"))) return audio;
            var req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(4)).build();
            var response = CLIENT.send(req, HttpResponse.BodyHandlers.ofInputStream());
            try (var in = response.body()) {
                if (response.statusCode() != 200) return audio;
                var limit = java.util.concurrent.CompletableFuture.runAsync(() -> {
                    try { in.close(); } catch (IOException ignored) {}
                }, java.util.concurrent.CompletableFuture.delayedExecutor(4, java.util.concurrent.TimeUnit.SECONDS));
                try {
                    byte[] bytes = in.readNBytes(2 * 1024 * 1024 + 1);
                    return bytes.length > 2 * 1024 * 1024 ? audio : embed(audio, bytes);
                } finally { limit.cancel(false); }
            }
        } catch (IOException | RuntimeException ignored) { return audio; }
    }

    static byte[] embed(byte[] audio, byte[] bytes) throws IOException {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return audio;
            var reader = readers.next();
            try {
                reader.setInput(input);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w <= 0 || h <= 0 || w > 2048 || h > 2048) return audio;
                int origSide = Math.min(w, h);
                var cropped = reader.read(0).getSubimage((w - origSide) / 2, (h - origSide) / 2, origSide, origSide);

                // Сохраняем квадратный hi-res JPEG (не больше исходного размера и MAX_HI_RES_SIDE)
                int hiSide = Math.min(origSide, MAX_HI_RES_SIDE);
                byte[] hiBytes = encodeSquareJpeg(cropped, hiSide, 0.90f);
                if (hiBytes != null && hiBytes.length > MAX_HI_RES_BYTES) {
                    hiBytes = encodeSquareJpeg(cropped, hiSide, 0.78f);
                }
                if (hiBytes != null && hiBytes.length > MAX_HI_RES_BYTES && hiSide > 512) {
                    hiSide = 512;
                    hiBytes = encodeSquareJpeg(cropped, hiSide, 0.85f);
                }
                if (hiBytes != null && hiBytes.length > MAX_HI_RES_BYTES) {
                    hiBytes = null;
                }

                // Всегда сохраняем 64x64 RGB футер для превью предмета, HUD и обратной совместимости
                var thumb = scaleSquareRgb(cropped, SIDE);
                int hiTotal = hiBytes != null ? (hiBytes.length + HI_META_BYTES) : 0;
                var out = ByteBuffer.allocate(audio.length + hiTotal + SIZE);
                out.put(audio);
                if (hiBytes != null) {
                    out.put(hiBytes);
                    out.putInt(hiSide);
                    out.putInt(hiBytes.length);
                    out.putLong(HI_TAG);
                }
                for (int y = 0; y < SIDE; y++) {
                    for (int x = 0; x < SIDE; x++) {
                        int c = thumb.getRGB(x, y);
                        out.put((byte) (c >> 16)).put((byte) (c >> 8)).put((byte) c);
                    }
                }
                return out.putLong(TAG).array();
            } finally { reader.dispose(); }
        }
    }

    private static BufferedImage scaleSquareRgb(BufferedImage src, int side) {
        var dst = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
        var g = dst.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                src.getWidth() > side ? RenderingHints.VALUE_INTERPOLATION_BICUBIC : RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(src, 0, 0, side, side, null);
        } finally {
            g.dispose();
        }
        return dst;
    }

    private static byte[] encodeSquareJpeg(BufferedImage src, int side, float quality) {
        BufferedImage rgb = scaleSquareRgb(src, side);
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) return null;
        ImageWriter writer = writers.next();
        try (var baos = new ByteArrayOutputStream(32 * 1024);
             var mcios = new MemoryCacheImageOutputStream(baos)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
            }
            writer.setOutput(mcios);
            writer.write(null, new IIOImage(rgb, null, null), param);
            mcios.flush();
            return baos.toByteArray();
        } catch (IOException e) {
            return null;
        } finally {
            writer.dispose();
        }
    }

    // Fixed-size trailer keeps untrusted image formats out of multiplayer playback.
    public static byte[] readFooter(RandomAccessFile file) throws IOException {
        long pos = file.getFilePointer(), end = file.length();
        if (end - pos <= SIZE) return null;
        try {
            file.seek(end - 8);
            if (file.readLong() != TAG) return null;
            file.seek(end - SIZE);
            byte[] rgb = new byte[SIZE - 8];
            file.readFully(rgb);
            return rgb;
        } finally { file.seek(pos); }
    }

    public static HiResImage readHiRes(RandomAccessFile file) throws IOException {
        long pos = file.getFilePointer(), end = file.length();
        if (end - pos <= SIZE + HI_META_BYTES) return null;
        try {
            file.seek(end - 8);
            if (file.readLong() != TAG) return null;
            long hiEnd = end - SIZE;
            file.seek(hiEnd - 8);
            if (file.readLong() != HI_TAG) return null;
            file.seek(hiEnd - HI_META_BYTES);
            int srcSide = file.readInt();
            int len = file.readInt();
            if (srcSide <= 0 || srcSide > 2048 || len <= 0 || len > MAX_HI_RES_BYTES) return null;
            long dataStart = hiEnd - HI_META_BYTES - len;
            if (dataStart < pos) return null;
            file.seek(dataStart);
            byte[] jpeg = new byte[len];
            file.readFully(jpeg);
            return new HiResImage(srcSide, jpeg);
        } finally { file.seek(pos); }
    }

    public static long trailerSize(RandomAccessFile file) throws IOException {
        long pos = file.getFilePointer(), end = file.length();
        if (end - pos <= SIZE) return 0;
        try {
            file.seek(end - 8);
            if (file.readLong() != TAG) return 0;
            long total = SIZE;
            long hiEnd = end - SIZE;
            if (hiEnd - pos >= HI_META_BYTES) {
                file.seek(hiEnd - 8);
                if (file.readLong() == HI_TAG) {
                    file.seek(hiEnd - HI_META_BYTES);
                    int srcSide = file.readInt();
                    int len = file.readInt();
                    if (srcSide > 0 && srcSide <= 2048 && len > 0 && len <= MAX_HI_RES_BYTES
                        && hiEnd - HI_META_BYTES - len >= pos) {
                        total += HI_META_BYTES + len;
                    }
                }
            }
            return total;
        } finally { file.seek(pos); }
    }
}
