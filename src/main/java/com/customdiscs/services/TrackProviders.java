// src/main/java/com/customdiscs/services/TrackProviders.java
package com.customdiscs.services;

import com.customdiscs.data.TokenStore;
import com.google.gson.*;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.regex.*;

public final class TrackProviders {
    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();
    private static final String YANDEX_SALT = "XGRlBW9FXlekgbPrRHuAle";
    private static final int MAX_HLS_BYTES = 25 * 1024 * 1024;

    public record ResolvedTrack(String source, String artist, String title, int durationSec,
                                int labelColor, InputStream audioStream, String artwork) {}

    private static String image(JsonObject obj, String... path) {
        JsonElement value = obj;
        for (String key : path) {
            if (value == null || !value.isJsonObject()) return "";
            value = value.getAsJsonObject().get(key);
        }
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    public static ResolvedTrack resolve(String url, TokenStore tokens) throws Exception {
        if (url.contains("soundcloud.com")) return resolveSoundCloud(url);
        if (url.contains("youtu.be") || url.contains("youtube.com")) return resolveYouTube(url);
        if (url.contains("music.yandex.")) return resolveYandex(url, tokens.yandexToken());
        if (url.contains("vk.com") || url.contains("vk.ru")) return resolveVk(url, tokens.vkToken(), tokens.vkSecret());
        throw new IllegalArgumentException("Неподдерживаемый сервис: " + url);
    }

    // 1. SoundCloud: автоскрейп 32-символьного client_id без логина
    private static ResolvedTrack resolveSoundCloud(String trackUrl) throws Exception {
        String clientId = scrapeSoundCloudClientId();
        String api = "https://api-v2.soundcloud.com/resolve?url="
            + URLEncoder.encode(trackUrl, StandardCharsets.UTF_8) + "&client_id=" + clientId;
        JsonObject track = JsonParser.parseString(getString(api, Map.of())).getAsJsonObject();

        String title = track.get("title").getAsString();
        String artist = track.getAsJsonObject("user").get("username").getAsString();
        int durationSec = track.get("duration").getAsInt() / 1000;

        String transcodingUrl = null;
        for (JsonElement el : track.getAsJsonObject("media").getAsJsonArray("transcodings")) {
            JsonObject t = el.getAsJsonObject();
            String proto = t.getAsJsonObject("format").get("protocol").getAsString();
            if ("progressive".equals(proto) || transcodingUrl == null) {
                transcodingUrl = t.get("url").getAsString();
            }
        }
        if (transcodingUrl == null) throw new IOException("У трека SoundCloud нет доступного потока");
        String streamJson = getString(transcodingUrl + "?client_id=" + clientId, Map.of());
        String directUrl = JsonParser.parseString(streamJson).getAsJsonObject().get("url").getAsString();
        InputStream audio = isHlsUrl(directUrl) ? downloadHls(directUrl) : openStream(directUrl);
        return new ResolvedTrack("soundcloud", artist, title, durationSec, 0xFF5500, audio, image(track, "artwork_url").replace("-large.", "-t300x300."));
    }

    private static String scrapeSoundCloudClientId() throws Exception {
        String html = getString("https://soundcloud.com/", Map.of());
        Matcher jsM = Pattern.compile("https://a-v2\\.sndcdn\\.com/assets/[^\"']+\\.js").matcher(html);
        String lastJs = null;
        while (jsM.find()) lastJs = jsM.group();
        if (lastJs == null) throw new IOException("Не найден JS-бандл SoundCloud");
        String js = getString(lastJs, Map.of());
        Matcher idM = Pattern.compile("client_id:\"([a-zA-Z0-9]{32})\"").matcher(js);
        if (!idM.find()) throw new IOException("Не удалось извлечь client_id SoundCloud");
        return idM.group(1);
    }

    // 2. YouTube: InnerTube с фоллбэком клиентов VISIONOS -> ANDROID_VR -> IOS
    private static ResolvedTrack resolveYouTube(String url) throws Exception {
        Matcher m = Pattern.compile("(?:[?&]v=|youtu\\.be/|shorts/|embed/)([A-Za-z0-9_-]{11})").matcher(url);
        if (!m.find()) throw new IllegalArgumentException("Не удалось извлечь videoId из ссылки YouTube");
        String videoId = m.group(1);

        String[] clientPayloads = {
            """
            {"videoId":"%s","context":{"client":{"clientName":"VISIONOS","clientVersion":"0.1"}}}
            """.formatted(videoId),
            """
            {"videoId":"%s","context":{"client":{"clientName":"ANDROID_VR","clientVersion":"1.60.19","deviceMake":"Oculus","deviceModel":"Quest 3","androidSdkVersion":32,"osName":"Android","osVersion":"12L"}}}
            """.formatted(videoId),
            """
            {"videoId":"%s","context":{"client":{"clientName":"IOS","clientVersion":"20.10.4","deviceMake":"Apple","deviceModel":"iPhone16,2","osName":"iPhone","osVersion":"18.3.2.22D82"}}}
            """.formatted(videoId)
        };

        String lastError = "Поток YouTube недоступен";
        for (String body : clientPayloads) {
            HttpRequest req = HttpRequest.newBuilder(URI.create("https://www.youtube.com/youtubei/v1/player"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("User-Agent", "Mozilla/5.0")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            HttpResponse<String> response = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                lastError = "YouTube вернул HTTP " + response.statusCode();
                continue;
            }
            JsonObject resp = JsonParser.parseString(response.body()).getAsJsonObject();
            JsonObject playability = resp.has("playabilityStatus") && resp.get("playabilityStatus").isJsonObject()
                ? resp.getAsJsonObject("playabilityStatus") : null;
            JsonObject details = resp.has("videoDetails") && resp.get("videoDetails").isJsonObject()
                ? resp.getAsJsonObject("videoDetails") : null;
            JsonObject streaming = resp.has("streamingData") && resp.get("streamingData").isJsonObject()
                ? resp.getAsJsonObject("streamingData") : null;

            if (details == null || streaming == null) {
                if (playability != null && playability.has("reason")) {
                    lastError = "YouTube: " + playability.get("reason").getAsString();
                } else if (playability != null && playability.has("status")) {
                    lastError = "YouTube статус: " + playability.get("status").getAsString();
                }
                continue;
            }

            String title = details.has("title") ? details.get("title").getAsString() : videoId;
            String artist = details.has("author") ? details.get("author").getAsString() : "YouTube";
            int durationSec = details.has("lengthSeconds")
                ? Integer.parseInt(details.get("lengthSeconds").getAsString()) : 0;

            String audioUrl = pickYouTubeAudioUrl(streaming);
            if (audioUrl == null) {
                lastError = "YouTube не отдал аудиопоток (возможно, требуется вход/ограничение)";
                continue;
            }
            InputStream audio = isHlsUrl(audioUrl) ? downloadHls(audioUrl) : openStream(audioUrl);
            return new ResolvedTrack("youtube", artist, title, durationSec, 0xFF3333, audio, "https://i.ytimg.com/vi/" + videoId + "/mqdefault.jpg");
        }
        throw new IOException(lastError);
    }

    private static String pickYouTubeAudioUrl(JsonObject streaming) {
        String fallbackM4a = null;
        if (streaming.has("adaptiveFormats") && streaming.get("adaptiveFormats").isJsonArray()) {
            for (JsonElement el : streaming.getAsJsonArray("adaptiveFormats")) {
                if (!el.isJsonObject()) continue;
                JsonObject f = el.getAsJsonObject();
                if (!f.has("url")) continue;
                int itag = f.has("itag") ? f.get("itag").getAsInt() : -1;
                if (itag == 140) return f.get("url").getAsString();
                String mime = f.has("mimeType") ? f.get("mimeType").getAsString() : "";
                if (fallbackM4a == null && (itag == 141 || itag == 139 || mime.startsWith("audio/mp4"))) {
                    fallbackM4a = f.get("url").getAsString();
                }
            }
        }
        if (fallbackM4a != null) return fallbackM4a;
        if (streaming.has("hlsManifestUrl")) {
            return streaming.get("hlsManifestUrl").getAsString();
        }
        return null;
    }

    // 3. Яндекс Музыка: OAuth -> /download-info -> XML -> MD5 с солью
    private static ResolvedTrack resolveYandex(String url, String token) throws Exception {
        if (token.isBlank()) throw new IllegalStateException("Нужна авторизация в Яндекс Музыке (кнопка «Аккаунты»)");
        Matcher m = Pattern.compile("track/(\\d+)").matcher(url);
        if (!m.find()) throw new IllegalArgumentException("Некорректная ссылка Яндекс Музыки");
        String trackId = m.group(1);
        Map<String, String> auth = Map.of("Authorization", "OAuth " + token);

        JsonObject meta = JsonParser.parseString(getString("https://api.music.yandex.net/tracks/" + trackId, auth))
            .getAsJsonObject().getAsJsonArray("result").get(0).getAsJsonObject();
        String title = meta.get("title").getAsString();
        String artist = meta.getAsJsonArray("artists").get(0).getAsJsonObject().get("name").getAsString();
        int durationSec = meta.get("durationMs").getAsInt() / 1000;

        JsonArray infos = JsonParser.parseString(
            getString("https://api.music.yandex.net/tracks/" + trackId + "/download-info", auth)
        ).getAsJsonObject().getAsJsonArray("result");
        String infoUrl = infos.get(0).getAsJsonObject().get("downloadInfoUrl").getAsString();

        String xml = getString(infoUrl, auth);
        String host = extractXml(xml, "host"), path = extractXml(xml, "path"),
               ts = extractXml(xml, "ts"), s = extractXml(xml, "s");
        String sign = md5(YANDEX_SALT + path.substring(1) + s);
        String mp3Url = "https://" + host + "/get-mp3/" + sign + "/" + ts + path;
        return new ResolvedTrack("yandex", artist, title, durationSec, 0xFFCC00, openStream(mp3Url), "https://" + image(meta, "coverUri").replace("%%", "200x200"));
    }

    // 4. VK: audio.getById с MD5 sig + универсальный HLS (AES-128-CBC)
    private static ResolvedTrack resolveVk(String url, String token, String secret) throws Exception {
        if (token.isBlank()) throw new IllegalStateException("Нужна авторизация в VK (кнопка «Аккаунты»)");
        Matcher m = Pattern.compile("audio(-?\\d+_\\d+)").matcher(url);
        if (!m.find()) throw new IllegalArgumentException("Ссылка VK должна содержать audio<ownerId>_<audioId>");
        String audioId = m.group(1);

        String path = "/method/audio.getById?audios=" + audioId + "&v=5.131&access_token=" + token;
        String sig = secret.isBlank() ? "" : "&sig=" + md5(path + secret);
        String jsonStr = getString("https://api.vk.ru" + path + sig, Map.of("User-Agent", "VKAndroidApp/7.26-13564"));
        JsonObject root = JsonParser.parseString(jsonStr).getAsJsonObject();
        if (root.has("error")) {
            JsonObject err = root.getAsJsonObject("error");
            throw new IOException("VK API ошибка " + err.get("error_code").getAsInt()
                + ": " + err.get("error_msg").getAsString());
        }
        JsonArray respArr = root.getAsJsonArray("response");
        if (respArr == null || respArr.isEmpty()) throw new IOException("VK не вернул данные трека");
        JsonObject item = respArr.get(0).getAsJsonObject();

        String artist = item.get("artist").getAsString();
        String title = item.get("title").getAsString();
        int durationSec = item.get("duration").getAsInt();
        String streamUrl = item.has("url") ? item.get("url").getAsString() : "";
        if (streamUrl.isBlank() || streamUrl.contains("audio_api_unavailable")) {
            throw new IOException("VK не отдал поток (проверь токен/доступность трека)");
        }
        InputStream stream = isHlsUrl(streamUrl) ? downloadHls(streamUrl) : openStream(streamUrl);
        return new ResolvedTrack("vk", artist, title, durationSec, 0x2787F5, stream, image(item, "album", "thumb", "photo_300"));
    }

    /** Универсальный загрузчик HLS: мастер-плейлисты, #EXT-X-MAP (fMP4), #EXT-X-MEDIA-SEQUENCE, AES-128-CBC + IV */
    private static InputStream downloadHls(String m3u8Url) throws Exception {
        String playlist = getString(m3u8Url, Map.of());
        URI baseUri = URI.create(m3u8Url);

        // Если это мастер-плейлист — выбираем аудио-вариант
        if (playlist.contains("#EXT-X-STREAM-INF") || playlist.contains("#EXT-X-MEDIA:TYPE=AUDIO")) {
            String subUrl = pickAudioVariantUrl(playlist, baseUri);
            if (subUrl == null) throw new IOException("Не найден аудио-вариант в мастер-плейлисте HLS");
            m3u8Url = subUrl;
            baseUri = URI.create(m3u8Url);
            playlist = getString(m3u8Url, Map.of());
        }

        String[] lines = playlist.split("\\r?\\n");
        ByteArrayOutputStream merged = new ByteArrayOutputStream(2 * 1024 * 1024);

        byte[] aesKey = null;
        byte[] explicitIv = null;
        long seq = 0;

        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;

            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                seq = Long.parseLong(line.substring("#EXT-X-MEDIA-SEQUENCE:".length()).trim());
            } else if (line.startsWith("#EXT-X-MAP:")) {
                Matcher um = Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
                if (um.find()) {
                    byte[] initSeg = downloadBytesLimited(baseUri.resolve(um.group(1)).toString(), merged.size());
                    merged.write(initSeg);
                }
            } else if (line.startsWith("#EXT-X-KEY:")) {
                if (line.contains("METHOD=AES-128")) {
                    Matcher km = Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
                    if (km.find()) {
                        aesKey = downloadBytesLimited(baseUri.resolve(km.group(1)).toString(), 0);
                    }
                    Matcher ivm = Pattern.compile("IV=0x([0-9a-fA-F]{1,32})").matcher(line);
                    explicitIv = ivm.find() ? parseHexIv(ivm.group(1)) : null;
                } else if (line.contains("METHOD=NONE")) {
                    aesKey = null;
                    explicitIv = null;
                }
            } else if (!line.startsWith("#")) {
                String segUrl = baseUri.resolve(line).toString();
                byte[] seg = downloadBytesLimited(segUrl, merged.size());
                if (aesKey != null) {
                    byte[] iv = (explicitIv != null) ? explicitIv : seqToIv(seq);
                    Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
                    cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(aesKey, "AES"), new IvParameterSpec(iv));
                    seg = cipher.doFinal(seg);
                }
                if (merged.size() + seg.length > MAX_HLS_BYTES) {
                    throw new IOException("Размер HLS-потока превысил лимит 25 МБ");
                }
                merged.write(seg);
                seq++;
            }
        }
        return new ByteArrayInputStream(merged.toByteArray());
    }

    private static String pickAudioVariantUrl(String master, URI baseUri) {
        String[] lines = master.split("\\r?\\n");
        // 1. Приоритет: отдельная аудиодорожка #EXT-X-MEDIA:TYPE=AUDIO
        for (String line : lines) {
            if (line.startsWith("#EXT-X-MEDIA:") && line.contains("TYPE=AUDIO")) {
                Matcher m = Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
                if (m.find()) return baseUri.resolve(m.group(1)).toString();
            }
        }
        // 2. Иначе первый не-комментарий после #EXT-X-STREAM-INF
        boolean expectUrl = false;
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                expectUrl = true;
            } else if (expectUrl && !line.isEmpty() && !line.startsWith("#")) {
                return baseUri.resolve(line).toString();
            }
        }
        return null;
    }

    private static byte[] seqToIv(long seq) {
        byte[] iv = new byte[16];
        for (int i = 0; i < 8; i++) {
            iv[15 - i] = (byte) ((seq >>> (8 * i)) & 0xFF);
        }
        return iv;
    }

    private static byte[] parseHexIv(String hex) {
        String padded = "0".repeat(Math.max(0, 32 - hex.length())) + hex;
        byte[] iv = new byte[16];
        for (int i = 0; i < 16; i++) {
            iv[i] = (byte) Integer.parseInt(padded.substring(i * 2, i * 2 + 2), 16);
        }
        return iv;
    }

    private static boolean isHlsUrl(String url) {
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.contains(".m3u8") || lower.contains("playlist.m3u8") || lower.contains("hls");
    }

    private static String getString(String url, Map<String, String> headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15));
        headers.forEach(b::header);
        HttpResponse<String> resp = HTTP.send(b.GET().build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("HTTP " + resp.statusCode() + " при запросе " + URI.create(url).getHost());
        }
        return resp.body();
    }

    private static InputStream openStream(String url) throws Exception {
        HttpResponse<InputStream> resp = HTTP.send(
            HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).GET().build(),
            HttpResponse.BodyHandlers.ofInputStream()
        );
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            resp.body().close();
            throw new IOException("HTTP " + resp.statusCode() + " при загрузке аудио");
        }
        return resp.body();
    }

    private static byte[] downloadBytesLimited(String url, int alreadyLoaded) throws Exception {
        try (InputStream in = openStream(url)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (alreadyLoaded + out.size() + n > MAX_HLS_BYTES) {
                    throw new IOException("Размер HLS-потока превысил лимит 25 МБ");
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static String extractXml(String xml, String tag) {
        Matcher m = Pattern.compile("<" + tag + ">([^<]+)</" + tag + ">").matcher(xml);
        return m.find() ? m.group(1) : "";
    }

    private static String md5(String input) throws Exception {
        byte[] digest = MessageDigest.getInstance("MD5").digest(input.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(32);
        for (byte b : digest) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
