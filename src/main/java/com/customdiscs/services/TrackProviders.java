// src/main/java/com/customdiscs/services/TrackProviders.java
package com.customdiscs.services;

import com.customdiscs.data.TokenStore;
import com.google.gson.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.regex.*;

public final class TrackProviders {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();
    private static final String YANDEX_SALT = "XGRlBW9FXlekgbPrRHuAle";
    private static final int MAX_HLS_BYTES = 25 * 1024 * 1024;
    private static final Pattern VK_AUDIO_RE = Pattern.compile("audio(-?\\d+_\\d+(?:_[A-Za-z0-9]+)?)");
    private static final Pattern VK_PLAYLIST_RE = Pattern.compile("(?:playlist|album)/(-?\\d+)_(\\d+)(?:[_/]([A-Za-z0-9]+))?|playlist(-?\\d+)_(\\d+)(?:_([A-Za-z0-9]+))?");
    private static final Pattern YANDEX_USER_PLAYLIST_RE = Pattern.compile("users/([^/?#]+)/playlists/(\\d+)");
    private static final Pattern YT_PLAYLIST_RE = Pattern.compile("[?&]list=([A-Za-z0-9_-]+)");
    private static final Pattern YT_VIDEO_ID_JSON_RE = Pattern.compile("\"videoId\":\"([A-Za-z0-9_-]{11})\"");

    public record ResolvedTrack(String source, String artist, String title, int durationSec,
                                int labelColor, InputStream audioStream, String artwork) {}

    public record FavoriteTrack(String source, String url, String artist, String title,
                                int durationSec, int labelColor, String artwork) {}

    /** Облегчённый дескриптор потока без скачивания аудиофайла целиком (для мгновенного стриминга и префетча). */
    public record StreamDescriptor(String source, String artist, String title, int durationSec,
                                   int labelColor, String artwork, String streamUrl,
                                   Map<String, String> headers, boolean hls,
                                   List<YouTubeExtractor.StreamCandidate> candidates) {
        public StreamDescriptor(String source, String artist, String title, int durationSec,
                                int labelColor, String artwork, String streamUrl,
                                Map<String, String> headers, boolean hls) {
            this(source, artist, title, durationSec, labelColor, artwork, streamUrl, headers, hls, List.of());
        }
    }

    /** Резолвит метаданные и прямую ссылку на поток без предварительного скачивания аудио. */
    public static StreamDescriptor resolveStreamDescriptor(String url, TokenStore tokens) throws Exception {
        if (url.contains("soundcloud.com")) return resolveSoundCloudDescriptor(url);
        if (url.contains("youtu.be") || url.contains("youtube.com")) return resolveYouTubeDescriptor(url, tokens.youtubeCookies());
        if (url.contains("music.yandex.")) return resolveYandexDescriptor(url, tokens.yandexToken());
        if (url.contains("vk.com") || url.contains("vk.ru")) return resolveVkDescriptor(url, tokens);
        throw new IllegalArgumentException("Неподдерживаемый сервис: " + url);
    }

    /** Открывает живой прогрессивный InputStream (с перебором резервных кандидатов и докачкой по Range). */
    public static InputStream openStreamingAudio(StreamDescriptor desc) throws Exception {
        List<YouTubeExtractor.StreamCandidate> cands = desc.candidates();
        if (cands != null && !cands.isEmpty()) {
            Exception lastErr = null;
            for (YouTubeExtractor.StreamCandidate c : cands) {
                try {
                    return c.hls() ? openHlsStreaming(c.url(), c.headers()) : openSpoolingStream(c.url(), c.headers());
                } catch (Exception e) {
                    LOGGER.warn("Streaming candidate failed ({}): {}", desc.source(), e.getMessage());
                    lastErr = e;
                }
            }
            if (lastErr != null) throw lastErr;
        }
        if (desc.hls()) {
            return openHlsStreaming(desc.streamUrl(), desc.headers());
        }
        return openSpoolingStream(desc.streamUrl(), desc.headers());
    }

    public static final int DEFAULT_FAVORITES_LIMIT = 2000;

    /** Выгружает список избранных треков пользователя из VK, Яндекс Музыки, YouTube или SoundCloud. */
    public static List<FavoriteTrack> fetchFavorites(String service, TokenStore tokens, int limit) throws Exception {
        return fetchFavorites(service, tokens, limit, null);
    }

    /** Выгружает все страницы избранного (до limit, макс. 5000) с коллбэком промежуточного прогресса. */
    public static List<FavoriteTrack> fetchFavorites(
        String service, TokenStore tokens, int limit,
        java.util.function.Consumer<List<FavoriteTrack>> onProgress
    ) throws Exception {
        int cap = Math.max(1, Math.min(5000, limit <= 0 ? DEFAULT_FAVORITES_LIMIT : limit));
        if ("vk".equalsIgnoreCase(service)) {
            return fetchVkFavorites(tokens, cap, onProgress);
        }
        if ("yandex".equalsIgnoreCase(service)) {
            return fetchYandexFavorites(tokens, cap, onProgress);
        }
        if ("youtube".equalsIgnoreCase(service)) {
            return fetchYouTubeFavorites(tokens, cap, onProgress);
        }
        if ("soundcloud".equalsIgnoreCase(service)) {
            return fetchSoundCloudFavorites(tokens, cap, onProgress);
        }
        throw new IllegalArgumentException("Неизвестный сервис избранного: " + service);
    }

    private static List<FavoriteTrack> fetchYouTubeFavorites(
        TokenStore tokens, int limit, java.util.function.Consumer<List<FavoriteTrack>> onProgress
    ) throws Exception {
        String cookies = YouTubeExtractor.normalizeCookiesInput(tokens.youtubeCookies());
        if (cookies.isBlank()) {
            throw new IllegalStateException("Для избранного YouTube нужны cookies (кнопка «Акк.» → Web)");
        }
        String sapisidAuth = YouTubeExtractor.generateSapisidHash(cookies, "https://music.youtube.com");

        // 1. Основной метод из YouTubeClient.cpp: InnerTube WEB_REMIX browseId="VLLM" (YouTube Music -> Liked Music)
        List<FavoriteTrack> list = fetchYouTubeMusicBrowse("VLLM", cookies, sapisidAuth, limit, onProgress);
        // 2. Резерв: общие лайкнутые видео (VLLL / playlist?list=LL), если в YouTube Music пусто
        if (list.isEmpty()) {
            list = fetchYouTubeMusicBrowse("VLLL", cookies, sapisidAuth, limit, onProgress);
        }
        if (list.isEmpty()) {
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("User-Agent", VkDeviceProfile.UA_WEB);
            headers.put("Cookie", cookies);
            headers.put("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8");
            list = parseYouTubePlaylistPage("https://www.youtube.com/playlist?list=LL", headers, limit);
        }
        if (list.isEmpty()) {
            throw new IOException("Не найдены лайкнутые треки в YouTube Music (проверьте cookies в «Акк.» → Web)");
        }
        return list;
    }

    /** Точный порт YouTubeClient::FetchLikedMusic (POST music.youtube.com/youtubei/v1/browse, WEB_REMIX + SAPISIDHASH). */
    private static List<FavoriteTrack> fetchYouTubeMusicBrowse(
        String browseId, String cookies, String sapisidAuth, int limit,
        java.util.function.Consumer<List<FavoriteTrack>> onProgress
    ) throws IOException {
        List<FavoriteTrack> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String continuation = "";

        for (int page = 0; page < 25 && result.size() < limit; page++) {
            String endpoint = continuation.isEmpty()
                ? "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false"
                : "https://music.youtube.com/youtubei/v1/browse?continuation="
                    + URLEncoder.encode(continuation, StandardCharsets.UTF_8) + "&prettyPrint=false";

            JsonObject clientObj = new JsonObject();
            clientObj.addProperty("clientName", "WEB_REMIX");
            clientObj.addProperty("clientVersion", "1.20250101.01.00");
            clientObj.addProperty("hl", "ru");
            clientObj.addProperty("gl", "US");

            JsonObject contextObj = new JsonObject();
            contextObj.add("client", clientObj);

            JsonObject payload = new JsonObject();
            payload.add("context", contextObj);
            if (continuation.isEmpty()) {
                payload.addProperty("browseId", browseId);
            } else {
                payload.addProperty("continuation", continuation);
            }

            HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("User-Agent", VkDeviceProfile.UA_WEB)
                .header("Origin", "https://music.youtube.com")
                .header("Referer", "https://music.youtube.com/")
                .header("X-Origin", "https://music.youtube.com")
                .header("X-YouTube-Client-Name", "67")
                .header("X-YouTube-Client-Version", "1.20250101.01.00")
                .header("X-Goog-AuthUser", "0")
                .header("Accept", "*/*")
                .header("Cookie", cookies);
            if (!sapisidAuth.isEmpty()) {
                rb.header("Authorization", sapisidAuth);
            }

            try {
                HttpResponse<String> resp = HTTP.send(
                    rb.POST(HttpRequest.BodyPublishers.ofString(payload.toString())).build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                if (resp.statusCode() == 401 || resp.statusCode() == 403) {
                    throw new IOException("Cookies YouTube Music истекли (HTTP " + resp.statusCode() + ") — обновите через «Акк.» → Web");
                }
                if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                    LOGGER.warn("YouTube Music browse HTTP {} for {}", resp.statusCode(), browseId);
                    break;
                }
                String body = resp.body();
                JsonObject root = JsonParser.parseString(body).getAsJsonObject();
                int before = result.size();
                parseYtMusicBrowseTracks(root, result, seen, limit);

                if (result.isEmpty() && page == 0 && body.contains("\"key\":\"logged_in\",\"value\":\"0\"")) {
                    throw new IOException("Cookies YouTube не авторизованы — войдите через «Акк.» → Web и нажмите «Передать cookies»");
                }
                if (result.size() > before && onProgress != null) {
                    onProgress.accept(List.copyOf(result));
                }
                if (result.size() == before || result.size() >= limit) {
                    break;
                }
                continuation = extractYtContinuationToken(root);
                if (continuation.isEmpty()) {
                    break;
                }
            } catch (IOException ioe) {
                throw ioe;
            } catch (Exception e) {
                LOGGER.warn("YouTube Music browse failed for {}: {}", browseId, e.getMessage());
                break;
            }
        }
        return result;
    }

    /** Точный порт YouTubeClient::parseTracksFromBrowseResponse (musicResponsiveListItemRenderer + playlistVideoRenderer). */
    static void parseYtMusicBrowseTracks(JsonElement el, List<FavoriteTrack> out, Set<String> seen, int limit) {
        if (el == null || out.size() >= limit) return;
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();

            if (obj.has("musicResponsiveListItemRenderer") && obj.get("musicResponsiveListItemRenderer").isJsonObject()) {
                JsonObject r = obj.getAsJsonObject("musicResponsiveListItemRenderer");
                String vid = image(r, "playlistItemData", "videoId");
                if (vid.isEmpty()) {
                    vid = image(r, "navigationEndpoint", "watchEndpoint", "videoId");
                }
                if (vid.isEmpty()) {
                    vid = image(r, "overlay", "musicItemThumbnailOverlayRenderer", "content",
                        "musicPlayButtonRenderer", "playNavigationEndpoint", "watchEndpoint", "videoId");
                }

                JsonArray cols = r.has("flexColumns") && r.get("flexColumns").isJsonArray()
                    ? r.getAsJsonArray("flexColumns") : new JsonArray();
                if (vid.isEmpty() && !cols.isEmpty() && cols.get(0).isJsonObject()) {
                    JsonArray runs0 = getYtColumnRuns(cols.get(0).getAsJsonObject(), "musicResponsiveListItemFlexColumnRenderer");
                    if (!runs0.isEmpty() && runs0.get(0).isJsonObject()) {
                        vid = image(runs0.get(0).getAsJsonObject(), "navigationEndpoint", "watchEndpoint", "videoId");
                    }
                }

                if (!vid.isEmpty() && seen.add(vid)) {
                    String title = "";
                    if (!cols.isEmpty() && cols.get(0).isJsonObject()) {
                        JsonArray runs0 = getYtColumnRuns(cols.get(0).getAsJsonObject(), "musicResponsiveListItemFlexColumnRenderer");
                        if (!runs0.isEmpty() && runs0.get(0).isJsonObject()) {
                            title = image(runs0.get(0).getAsJsonObject(), "text");
                        }
                    }

                    String artist = "";
                    int dur = 0;
                    for (int i = 1; i < cols.size(); i++) {
                        if (!cols.get(i).isJsonObject()) continue;
                        JsonArray runs = getYtColumnRuns(cols.get(i).getAsJsonObject(), "musicResponsiveListItemFlexColumnRenderer");
                        for (JsonElement rv : runs) {
                            if (!rv.isJsonObject()) continue;
                            String t = image(rv.getAsJsonObject(), "text").trim();
                            if (t.isEmpty() || "•".equals(t) || "-".equals(t)
                                || "Song".equalsIgnoreCase(t) || "Песня".equalsIgnoreCase(t)
                                || "Video".equalsIgnoreCase(t) || "Видео".equalsIgnoreCase(t)) {
                                continue;
                            }
                            int parsedDur = parseColonDuration(t);
                            if (parsedDur > 0) {
                                dur = parsedDur;
                            } else if (artist.isEmpty()) {
                                artist = t;
                            }
                        }
                    }

                    if (dur == 0 && r.has("fixedColumns") && r.get("fixedColumns").isJsonArray()) {
                        for (JsonElement fc : r.getAsJsonArray("fixedColumns")) {
                            if (!fc.isJsonObject()) continue;
                            JsonArray fRuns = getYtColumnRuns(fc.getAsJsonObject(), "musicResponsiveListItemFixedColumnRenderer");
                            for (JsonElement fr : fRuns) {
                                if (!fr.isJsonObject()) continue;
                                int parsedDur = parseColonDuration(image(fr.getAsJsonObject(), "text").trim());
                                if (parsedDur > 0) {
                                    dur = parsedDur;
                                    break;
                                }
                            }
                            if (dur > 0) break;
                        }
                    }

                    String cover = "";
                    if (r.has("thumbnail") && r.get("thumbnail").isJsonObject()) {
                        JsonObject mtr = r.getAsJsonObject("thumbnail");
                        if (mtr.has("musicThumbnailRenderer") && mtr.get("musicThumbnailRenderer").isJsonObject()) {
                            JsonObject th = mtr.getAsJsonObject("musicThumbnailRenderer");
                            if (th.has("thumbnail") && th.get("thumbnail").isJsonObject()) {
                                JsonObject inner = th.getAsJsonObject("thumbnail");
                                if (inner.has("thumbnails") && inner.get("thumbnails").isJsonArray()) {
                                    JsonArray thumbs = inner.getAsJsonArray("thumbnails");
                                    if (!thumbs.isEmpty() && thumbs.get(thumbs.size() - 1).isJsonObject()) {
                                        cover = image(thumbs.get(thumbs.size() - 1).getAsJsonObject(), "url");
                                    }
                                }
                            }
                        }
                    }
                    if (cover.isEmpty()) {
                        cover = "https://i.ytimg.com/vi/" + vid + "/hqdefault.jpg";
                    }

                    out.add(new FavoriteTrack(
                        "youtube",
                        "https://www.youtube.com/watch?v=" + vid,
                        artist.isEmpty() ? "YouTube Music" : artist,
                        title.isEmpty() ? vid : title,
                        dur,
                        0xFF3333,
                        cover
                    ));
                }
                return;
            }

            if (obj.has("playlistVideoRenderer") && obj.get("playlistVideoRenderer").isJsonObject()) {
                JsonObject vr = obj.getAsJsonObject("playlistVideoRenderer");
                String vid = image(vr, "videoId");
                if (!vid.isEmpty() && seen.add(vid)) {
                    String title = extractYtText(vr.get("title"));
                    String author = extractYtText(vr.get("shortBylineText"));
                    int dur = 0;
                    try {
                        String ls = image(vr, "lengthSeconds");
                        if (!ls.isEmpty()) dur = Integer.parseInt(ls);
                    } catch (NumberFormatException ignored) {}
                    if (dur == 0) {
                        dur = parseColonDuration(extractYtText(vr.get("lengthText")).trim());
                    }
                    out.add(new FavoriteTrack(
                        "youtube",
                        "https://www.youtube.com/watch?v=" + vid,
                        author.isEmpty() ? "YouTube" : author,
                        title.isEmpty() ? vid : title,
                        dur,
                        0xFF3333,
                        "https://i.ytimg.com/vi/" + vid + "/hqdefault.jpg"
                    ));
                }
                return;
            }

            for (var entry : obj.entrySet()) {
                parseYtMusicBrowseTracks(entry.getValue(), out, seen, limit);
                if (out.size() >= limit) return;
            }
        } else if (el.isJsonArray()) {
            for (JsonElement child : el.getAsJsonArray()) {
                parseYtMusicBrowseTracks(child, out, seen, limit);
                if (out.size() >= limit) return;
            }
        }
    }

    private static JsonArray getYtColumnRuns(JsonObject colWrapper, String rendererKey) {
        if (!colWrapper.has(rendererKey) || !colWrapper.get(rendererKey).isJsonObject()) return new JsonArray();
        JsonObject rend = colWrapper.getAsJsonObject(rendererKey);
        if (!rend.has("text") || !rend.get("text").isJsonObject()) return new JsonArray();
        JsonObject txt = rend.getAsJsonObject("text");
        return txt.has("runs") && txt.get("runs").isJsonArray() ? txt.getAsJsonArray("runs") : new JsonArray();
    }

    private static int parseColonDuration(String s) {
        if (s == null || s.indexOf(':') <= 0) return 0;
        String[] parts = s.split(":");
        try {
            if (parts.length == 2) {
                return Integer.parseInt(parts[0].trim()) * 60 + Integer.parseInt(parts[1].trim());
            } else if (parts.length == 3) {
                return Integer.parseInt(parts[0].trim()) * 3600
                    + Integer.parseInt(parts[1].trim()) * 60
                    + Integer.parseInt(parts[2].trim());
            }
        } catch (NumberFormatException ignored) {}
        return 0;
    }

    private static String extractYtContinuationToken(JsonElement el) {
        if (el == null) return "";
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            if (obj.has("continuationCommand") && obj.get("continuationCommand").isJsonObject()) {
                String tok = image(obj.getAsJsonObject("continuationCommand"), "token");
                if (!tok.isEmpty()) return tok;
            }
            if (obj.has("nextContinuationData") && obj.get("nextContinuationData").isJsonObject()) {
                String tok = image(obj.getAsJsonObject("nextContinuationData"), "continuation");
                if (!tok.isEmpty()) return tok;
            }
            for (var entry : obj.entrySet()) {
                String res = extractYtContinuationToken(entry.getValue());
                if (!res.isEmpty()) return res;
            }
        } else if (el.isJsonArray()) {
            for (JsonElement child : el.getAsJsonArray()) {
                String res = extractYtContinuationToken(child);
                if (!res.isEmpty()) return res;
            }
        }
        return "";
    }

    private static List<FavoriteTrack> parseYouTubePlaylistPage(String url, Map<String, String> headers, int limit) {
        try {
            String html = getString(url, headers);
            int marker = html.indexOf("var ytInitialData = ");
            if (marker < 0) marker = html.indexOf("window[\"ytInitialData\"] = ");
            if (marker < 0) return List.of();
            int start = html.indexOf('{', marker);
            if (start < 0) return List.of();
            String jsonStr = extractBalancedJson(html, start);
            if (jsonStr.isEmpty()) return List.of();
            JsonObject root = JsonParser.parseString(jsonStr).getAsJsonObject();
            List<FavoriteTrack> result = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            parseYtMusicBrowseTracks(root, result, seen, limit);
            return result;
        } catch (Exception e) {
            LOGGER.warn("YouTube favorites parse failed for {}: {}", url, e.getMessage());
            return List.of();
        }
    }

    private static String extractYtText(JsonElement el) {
        if (el == null || !el.isJsonObject()) return "";
        JsonObject o = el.getAsJsonObject();
        if (o.has("simpleText") && o.get("simpleText").isJsonPrimitive()) {
            return o.get("simpleText").getAsString();
        }
        if (o.has("runs") && o.get("runs").isJsonArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonElement r : o.getAsJsonArray("runs")) {
                if (r.isJsonObject()) sb.append(image(r.getAsJsonObject(), "text"));
            }
            return sb.toString();
        }
        return "";
    }

    private static String extractBalancedJson(String s, int openIdx) {
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        for (int i = openIdx; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (esc) esc = false;
                else if (c == '\\') esc = true;
                else if (c == '"') inStr = false;
            } else {
                if (c == '"') inStr = true;
                else if (c == '{') depth++;
                else if (c == '}') {
                    depth--;
                    if (depth == 0) return s.substring(openIdx, i + 1);
                }
            }
        }
        return "";
    }

    private static List<FavoriteTrack> fetchSoundCloudFavorites(
        TokenStore tokens, int limit, java.util.function.Consumer<List<FavoriteTrack>> onProgress
    ) throws Exception {
        String profile = tokens.soundcloudProfile().trim();
        if (profile.isEmpty()) {
            throw new IllegalStateException("Укажите ник/ссылку SoundCloud в окне «Акк.»");
        }
        String profileUrl = profile.startsWith("http://") || profile.startsWith("https://")
            ? profile
            : "https://soundcloud.com/" + profile.replaceFirst("^@", "");
        String clientId = scrapeSoundCloudClientId();
        String resolveApi = "https://api-v2.soundcloud.com/resolve?url="
            + URLEncoder.encode(profileUrl, StandardCharsets.UTF_8) + "&client_id=" + clientId;
        JsonObject user = JsonParser.parseString(getString(resolveApi, Map.of())).getAsJsonObject();
        if (!user.has("id")) {
            throw new IOException("Профиль SoundCloud не найден");
        }
        long userId = user.get("id").getAsLong();
        String nextUrl = "https://api-v2.soundcloud.com/users/" + userId
            + "/track_likes?client_id=" + clientId + "&limit=200&linked_partitioning=1";
        List<FavoriteTrack> list = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for (int page = 0; page < 25 && nextUrl != null && !nextUrl.isEmpty() && list.size() < limit; page++) {
            String reqUrl = nextUrl.contains("client_id=")
                ? nextUrl
                : nextUrl + (nextUrl.contains("?") ? "&" : "?") + "client_id=" + clientId;
            JsonObject root = JsonParser.parseString(getString(reqUrl, Map.of())).getAsJsonObject();
            JsonArray coll = root.getAsJsonArray("collection");
            if (coll == null || coll.isEmpty()) break;
            int before = list.size();
            for (JsonElement el : coll) {
                if (list.size() >= limit) break;
                if (!el.isJsonObject()) continue;
                JsonObject item = el.getAsJsonObject();
                JsonObject track = item.has("track") && item.get("track").isJsonObject()
                    ? item.getAsJsonObject("track") : null;
                if (track == null) continue;
                String perm = image(track, "permalink_url");
                if (perm.isEmpty() || !seen.add(perm)) continue;
                String title = image(track, "title");
                String artist = image(track, "user", "username");
                int dur = track.has("duration") ? track.get("duration").getAsInt() / 1000 : 0;
                String art = image(track, "artwork_url").replace("-large.", "-t500x500.");
                list.add(new FavoriteTrack("soundcloud", perm, artist, title, dur, 0xFF5500, art));
            }
            if (list.size() > before && onProgress != null) {
                onProgress.accept(List.copyOf(list));
            }
            JsonElement nextEl = root.get("next_href");
            nextUrl = (nextEl != null && nextEl.isJsonPrimitive()) ? nextEl.getAsString().trim() : "";
        }
        return list;
    }

    private static List<FavoriteTrack> fetchVkFavorites(
        TokenStore tokens, int limit, java.util.function.Consumer<List<FavoriteTrack>> onProgress
    ) throws Exception {
        if (!tokens.hasVk()) throw new IllegalStateException("Нужна авторизация в VK");
        TokenStore active = tokens;
        if (active.isVkExpired() && active.canRefreshVk()) {
            active = tryRefreshAndSaveVk(active);
        }
        List<FavoriteTrack> list = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int offset = 0;

        while (list.size() < limit) {
            int pageCount = Math.min(200, limit - list.size());
            List<Map.Entry<String, String>> params = new ArrayList<>();
            params.add(Map.entry("count", String.valueOf(pageCount)));
            params.add(Map.entry("offset", String.valueOf(offset)));
            params.add(Map.entry("access_token", active.vkToken()));
            params.add(Map.entry("v", VkDeviceProfile.API_VERSION_AUDIO));
            params.add(Map.entry("lang", "ru"));

            JsonObject root = vkSignedPost("audio.get", params, active.vkSecret());
            if (root.has("error")) {
                int code = root.getAsJsonObject("error").get("error_code").getAsInt();
                if (code == 6) {
                    Thread.sleep(450L);
                    root = vkSignedPost("audio.get", params, active.vkSecret());
                } else if ((code == 5 || code == 15 || code == 27) && active.canRefreshVk()) {
                    active = tryRefreshAndSaveVk(active);
                    final String refreshed = active.vkToken();
                    params.replaceAll(e -> e.getKey().equals("access_token")
                        ? Map.entry("access_token", refreshed) : e);
                    root = vkSignedPost("audio.get", params, active.vkSecret());
                }
            }
            if (root.has("error")) {
                JsonObject err = root.getAsJsonObject("error");
                throw new IOException("VK API ошибка " + err.get("error_code").getAsInt()
                    + ": " + err.get("error_msg").getAsString());
            }
            JsonObject resp = root.getAsJsonObject("response");
            JsonArray items = resp != null ? resp.getAsJsonArray("items") : null;
            if (items == null || items.isEmpty()) break;
            int before = list.size();
            for (JsonElement el : items) {
                if (list.size() >= limit) break;
                JsonObject item = el.getAsJsonObject();
                String oid = item.get("owner_id").getAsString();
                String aid = item.get("id").getAsString();
                String key = image(item, "access_key");
                String fullId = key.isEmpty() ? (oid + "_" + aid) : (oid + "_" + aid + "_" + key);
                if (!seen.add(fullId)) continue;
                list.add(new FavoriteTrack(
                    "vk",
                    "https://vk.com/audio" + fullId,
                    image(item, "artist"),
                    image(item, "title"),
                    item.has("duration") ? item.get("duration").getAsInt() : 0,
                    0x2787F5,
                    pickVkArtwork(item)
                ));
            }
            if (list.size() > before && onProgress != null) {
                onProgress.accept(List.copyOf(list));
            }
            if (items.size() < pageCount || list.size() >= limit) break;
            offset += items.size();
            Thread.sleep(120L);
        }
        return list;
    }

    private static List<FavoriteTrack> fetchYandexFavorites(
        TokenStore tokens, int limit, java.util.function.Consumer<List<FavoriteTrack>> onProgress
    ) throws Exception {
        if (!tokens.hasYandex()) throw new IllegalStateException("Нужна авторизация в Яндекс Музыке");
        Map<String, String> auth = Map.of(
            "Authorization", "OAuth " + tokens.yandexToken(),
            "User-Agent", YandexAuthHelper.USER_AGENT
        );
        String uid = tokens.yandexUserId();
        if (uid == null || uid.isBlank()) {
            YandexAuthHelper.ValidationResult vr = YandexAuthHelper.validateToken(tokens.yandexToken());
            if (!vr.ok() || vr.userId().isEmpty()) {
                throw new IOException("Не удалось получить UID Яндекса: " + vr.error());
            }
            uid = vr.userId();
        }
        JsonObject likesRoot = JsonParser.parseString(
            getString("https://api.music.yandex.net/users/" + uid + "/likes/tracks", auth)
        ).getAsJsonObject();
        JsonArray tracksArr = likesRoot.getAsJsonObject("result")
            .getAsJsonObject("library").getAsJsonArray("tracks");
        if (tracksArr == null || tracksArr.isEmpty()) return List.of();

        List<String> ids = new ArrayList<>();
        for (int i = 0; i < tracksArr.size() && ids.size() < limit; i++) {
            JsonObject t = tracksArr.get(i).getAsJsonObject();
            if (t.has("id") && t.get("id").isJsonPrimitive()) ids.add(t.get("id").getAsString());
        }
        if (ids.isEmpty()) return List.of();

        List<FavoriteTrack> list = new ArrayList<>();
        for (int start = 0; start < ids.size(); start += 200) {
            List<String> batch = ids.subList(start, Math.min(ids.size(), start + 200));
            HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.music.yandex.net/tracks"))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "OAuth " + tokens.yandexToken())
                .header("User-Agent", YandexAuthHelper.USER_AGENT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("track-ids=" + String.join(",", batch)))
                .build();
            HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new IOException("Яндекс HTTP " + resp.statusCode());
            }
            JsonArray metaArr = JsonParser.parseString(resp.body()).getAsJsonObject().getAsJsonArray("result");
            if (metaArr == null) continue;
            int before = list.size();
            for (JsonElement el : metaArr) {
                JsonObject obj = el.getAsJsonObject();
                String id = obj.has("id") ? obj.get("id").getAsString() : "";
                if (id.isEmpty()) continue;
                String title = image(obj, "title");
                StringBuilder artistSb = new StringBuilder();
                if (obj.has("artists") && obj.get("artists").isJsonArray()) {
                    JsonArray arr = obj.getAsJsonArray("artists");
                    for (int i = 0; i < arr.size(); i++) {
                        if (i > 0) artistSb.append(", ");
                        artistSb.append(image(arr.get(i).getAsJsonObject(), "name"));
                    }
                }
                int dur = obj.has("durationMs") ? obj.get("durationMs").getAsInt() / 1000 : 0;
                String coverUri = image(obj, "coverUri");
                String artwork = coverUri.isEmpty() ? "" : "https://" + coverUri.replace("%%", "600x600");
                list.add(new FavoriteTrack(
                    "yandex",
                    "https://music.yandex.ru/track/" + id,
                    artistSb.length() > 0 ? artistSb.toString() : "Yandex",
                    title,
                    dur,
                    0xFFCC00,
                    artwork
                ));
            }
            if (list.size() > before && onProgress != null) {
                onProgress.accept(List.copyOf(list));
            }
        }
        return list;
    }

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
        if (url.contains("youtu.be") || url.contains("youtube.com")) return resolveYouTube(url, tokens.youtubeCookies());
        if (url.contains("music.yandex.")) return resolveYandex(url, tokens.yandexToken());
        if (url.contains("vk.com") || url.contains("vk.ru")) return resolveVk(url, tokens);
        throw new IllegalArgumentException("Неподдерживаемый сервис: " + url);
    }

    /** Возвращает список URL отдельных треков (для плейлистов раскрывает до maxTracks; для одиночных — сам URL). */
    public static List<String> expandTrackUrls(String url, TokenStore tokens, int maxTracks) throws Exception {
        int limit = Math.max(1, maxTracks);
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("Пустая ссылка");
        }
        String trimmed = url.trim();
        if (trimmed.contains("soundcloud.com") && trimmed.contains("/sets/")) {
            return expandSoundCloudSet(trimmed, limit);
        }
        if (trimmed.contains("youtube.com/playlist") && YT_PLAYLIST_RE.matcher(trimmed).find()) {
            return expandYouTubePlaylist(trimmed, tokens.youtubeCookies(), limit);
        }
        if (trimmed.contains("music.yandex.") && YANDEX_USER_PLAYLIST_RE.matcher(trimmed).find()) {
            return expandYandexPlaylist(trimmed, tokens.yandexToken(), limit);
        }
        if ((trimmed.contains("vk.com") || trimmed.contains("vk.ru")) && VK_PLAYLIST_RE.matcher(trimmed).find()) {
            return expandVkPlaylist(trimmed, tokens, limit);
        }
        return List.of(trimmed);
    }

    public static String extractYouTubePlaylistId(String url) {
        if (url == null) return "";
        Matcher m = YT_PLAYLIST_RE.matcher(url);
        return m.find() ? m.group(1) : "";
    }

    public static boolean isPlaylistUrl(String url) {
        if (url == null || url.isBlank()) return false;
        String u = url.trim();
        return (u.contains("soundcloud.com") && u.contains("/sets/"))
            || (u.contains("youtube.com/playlist") && YT_PLAYLIST_RE.matcher(u).find())
            || (u.contains("music.yandex.") && YANDEX_USER_PLAYLIST_RE.matcher(u).find())
            || ((u.contains("vk.com") || u.contains("vk.ru")) && VK_PLAYLIST_RE.matcher(u).find());
    }

    private static List<String> expandSoundCloudSet(String url, int limit) throws Exception {
        String clientId = scrapeSoundCloudClientId();
        String api = "https://api-v2.soundcloud.com/resolve?url="
            + URLEncoder.encode(url, StandardCharsets.UTF_8) + "&client_id=" + clientId;
        JsonObject set = JsonParser.parseString(getString(api, Map.of())).getAsJsonObject();
        JsonArray tracks = set.getAsJsonArray("tracks");
        if (tracks == null || tracks.isEmpty()) {
            throw new IOException("Плейлист SoundCloud пуст");
        }
        List<String> urls = new ArrayList<>();
        for (JsonElement el : tracks) {
            if (urls.size() >= limit) break;
            JsonObject t = el.getAsJsonObject();
            String perm = image(t, "permalink_url");
            if (perm.isEmpty() && t.has("id")) {
                JsonObject full = JsonParser.parseString(
                    getString("https://api-v2.soundcloud.com/tracks/" + t.get("id").getAsLong() + "?client_id=" + clientId, Map.of())
                ).getAsJsonObject();
                perm = image(full, "permalink_url");
            }
            if (!perm.isEmpty()) urls.add(perm);
        }
        if (urls.isEmpty()) throw new IOException("Не удалось извлечь треки из плейлиста SoundCloud");
        return urls;
    }

    private static List<String> expandYouTubePlaylist(String url, String cookies, int limit) throws Exception {
        String listId = extractYouTubePlaylistId(url);
        if (listId.isEmpty()) throw new IllegalArgumentException("Некорректная ссылка на плейлист YouTube");
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");
        if (cookies != null && !cookies.isBlank()) headers.put("Cookie", cookies);
        String html = getString("https://www.youtube.com/playlist?list=" + listId, headers);
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        Matcher m = YT_VIDEO_ID_JSON_RE.matcher(html);
        while (m.find() && ids.size() < limit) {
            ids.add(m.group(1));
        }
        if (ids.isEmpty()) throw new IOException("Не удалось найти треки в плейлисте YouTube");
        List<String> urls = new ArrayList<>(ids.size());
        for (String id : ids) urls.add("https://www.youtube.com/watch?v=" + id);
        return urls;
    }

    private static List<String> expandYandexPlaylist(String url, String token, int limit) throws Exception {
        if (token.isBlank()) throw new IllegalStateException("Нужна авторизация в Яндекс Музыке (кнопка «Акк.»)");
        Matcher m = YANDEX_USER_PLAYLIST_RE.matcher(url);
        if (!m.find()) throw new IllegalArgumentException("Некорректная ссылка на плейлист Яндекс Музыки");
        String user = m.group(1);
        String kind = m.group(2);
        Map<String, String> auth = Map.of(
            "Authorization", "OAuth " + token,
            "User-Agent", YandexAuthHelper.USER_AGENT
        );
        JsonObject root = JsonParser.parseString(
            getString("https://api.music.yandex.net/users/" + URLEncoder.encode(user, StandardCharsets.UTF_8)
                + "/playlists/" + kind, auth)
        ).getAsJsonObject();
        JsonObject result = root.getAsJsonObject("result");
        JsonArray tracks = result != null ? result.getAsJsonArray("tracks") : null;
        if (tracks == null || tracks.isEmpty()) throw new IOException("Плейлист Яндекс Музыки пуст");
        List<String> urls = new ArrayList<>();
        for (JsonElement el : tracks) {
            if (urls.size() >= limit) break;
            JsonObject obj = el.getAsJsonObject();
            String id = "";
            if (obj.has("id") && obj.get("id").isJsonPrimitive()) id = obj.get("id").getAsString();
            else if (obj.has("track") && obj.get("track").isJsonObject()) id = image(obj.getAsJsonObject("track"), "id");
            if (!id.isEmpty()) urls.add("https://music.yandex.ru/track/" + id);
        }
        if (urls.isEmpty()) throw new IOException("Не удалось извлечь треки из плейлиста Яндекс Музыки");
        return urls;
    }

    private static List<String> expandVkPlaylist(String url, TokenStore tokens, int limit) throws Exception {
        if (!tokens.hasVk()) throw new IllegalStateException("Нужна авторизация в VK (кнопка «Акк.»)");
        Matcher m = VK_PLAYLIST_RE.matcher(url);
        if (!m.find()) throw new IllegalArgumentException("Некорректная ссылка на плейлист VK");
        String ownerId = m.group(1) != null ? m.group(1) : m.group(4);
        String albumId = m.group(2) != null ? m.group(2) : m.group(5);
        String accessKey = m.group(3) != null ? m.group(3) : (m.group(6) != null ? m.group(6) : "");

        TokenStore active = tokens;
        if (active.isVkExpired() && active.canRefreshVk()) {
            active = tryRefreshAndSaveVk(active);
        }

        List<Map.Entry<String, String>> params = new ArrayList<>();
        params.add(Map.entry("owner_id", ownerId));
        params.add(Map.entry("album_id", albumId));
        if (!accessKey.isEmpty()) params.add(Map.entry("access_key", accessKey));
        params.add(Map.entry("count", String.valueOf(limit)));
        params.add(Map.entry("access_token", active.vkToken()));
        params.add(Map.entry("v", VkDeviceProfile.API_VERSION_AUDIO));
        params.add(Map.entry("lang", "ru"));

        JsonObject root = vkSignedPost("audio.get", params, active.vkSecret());
        if (root.has("error")) {
            int code = root.getAsJsonObject("error").get("error_code").getAsInt();
            if ((code == 5 || code == 15 || code == 27) && active.canRefreshVk()) {
                active = tryRefreshAndSaveVk(active);
                final String refreshedToken = active.vkToken();
                params.replaceAll(e -> e.getKey().equals("access_token")
                    ? Map.entry("access_token", refreshedToken) : e);
                root = vkSignedPost("audio.get", params, active.vkSecret());
            }
        }
        if (root.has("error")) {
            JsonObject err = root.getAsJsonObject("error");
            throw new IOException("VK API ошибка " + err.get("error_code").getAsInt()
                + ": " + err.get("error_msg").getAsString());
        }
        JsonObject resp = root.getAsJsonObject("response");
        JsonArray items = resp != null ? resp.getAsJsonArray("items") : null;
        if (items == null || items.isEmpty()) throw new IOException("Плейлист VK пуст или недоступен");
        List<String> urls = new ArrayList<>();
        for (JsonElement el : items) {
            if (urls.size() >= limit) break;
            JsonObject item = el.getAsJsonObject();
            String oid = item.get("owner_id").getAsString();
            String aid = item.get("id").getAsString();
            String key = image(item, "access_key");
            String fullId = key.isEmpty() ? (oid + "_" + aid) : (oid + "_" + aid + "_" + key);
            urls.add("https://vk.com/audio" + fullId);
        }
        return urls;
    }

    // 1. SoundCloud: автоскрейп 32-символьного client_id без логина
    private static volatile String cachedSoundCloudClientId = "";
    private static volatile long cachedSoundCloudClientIdAtMs = 0L;

    record SoundCloudTranscoding(String url, String protocol, String mimeType,
                                 String preset, boolean snipped, int score) {}

    static List<SoundCloudTranscoding> rankSoundCloudTranscodings(JsonArray transcodings) {
        if (transcodings == null || transcodings.isEmpty()) return List.of();
        List<SoundCloudTranscoding> ranked = new ArrayList<>();
        for (JsonElement el : transcodings) {
            if (!el.isJsonObject()) continue;
            JsonObject t = el.getAsJsonObject();
            String url = image(t, "url");
            if (url.isEmpty()) continue;
            String proto = image(t, "format", "protocol").toLowerCase(Locale.ROOT);
            String mime = image(t, "format", "mime_type").toLowerCase(Locale.ROOT);
            String preset = image(t, "preset").toLowerCase(Locale.ROOT);
            boolean snipped = t.has("snipped") && t.get("snipped").isJsonPrimitive()
                && t.get("snipped").getAsBoolean();

            if (proto.contains("encrypted")) continue;
            if (mime.contains("opus") || mime.contains("ogg") || preset.contains("opus")) continue;

            int score = snipped ? -1000 : 0;
            if ("progressive".equals(proto) && mime.contains("mpeg")) {
                score += 500;
            } else if ("hls".equals(proto) && mime.contains("mp4") && (mime.contains("mp4a") || preset.contains("aac"))) {
                score += 400 + ((preset.contains("160") || preset.contains("hq")) ? 20 : 0);
            } else if ("hls".equals(proto) && mime.contains("mpeg") && !mime.contains("mpegurl")) {
                score += 350;
            } else if (mime.contains("mpegurl") || preset.contains("abr")) {
                score += 200;
            } else {
                score += 100;
            }
            ranked.add(new SoundCloudTranscoding(url, proto, mime, preset, snipped, score));
        }
        ranked.sort(Comparator.comparingInt(SoundCloudTranscoding::score).reversed());
        return ranked;
    }

    private static StreamDescriptor resolveSoundCloudDescriptor(String trackUrl) throws Exception {
        String clientId = scrapeSoundCloudClientId();
        String api = "https://api-v2.soundcloud.com/resolve?url="
            + URLEncoder.encode(trackUrl, StandardCharsets.UTF_8) + "&client_id=" + clientId;
        JsonObject track = JsonParser.parseString(getString(api, Map.of())).getAsJsonObject();

        String title = track.get("title").getAsString();
        String artist = track.getAsJsonObject("user").get("username").getAsString();
        int durationSec = track.get("duration").getAsInt() / 1000;

        JsonArray transcodings = (track.has("media") && track.get("media").isJsonObject())
            ? track.getAsJsonObject("media").getAsJsonArray("transcodings") : null;
        List<SoundCloudTranscoding> ranked = rankSoundCloudTranscodings(transcodings);
        if (ranked.isEmpty()) {
            boolean hasEncrypted = false;
            boolean hasOpus = false;
            if (transcodings != null) {
                for (JsonElement el : transcodings) {
                    if (!el.isJsonObject()) continue;
                    JsonObject t = el.getAsJsonObject();
                    String proto = image(t, "format", "protocol").toLowerCase(Locale.ROOT);
                    String mime = image(t, "format", "mime_type").toLowerCase(Locale.ROOT);
                    String preset = image(t, "preset").toLowerCase(Locale.ROOT);
                    if (proto.contains("encrypted")) hasEncrypted = true;
                    if (mime.contains("opus") || mime.contains("ogg") || preset.contains("opus")) hasOpus = true;
                }
            }
            if (hasEncrypted) {
                throw new IOException("Трек SoundCloud защищён DRM (SoundCloud Go+) — незашифрованный MP3/AAC поток недоступен");
            }
            if (hasOpus) {
                throw new IOException("Трек SoundCloud доступен только в формате Opus (требуется MP3/AAC)");
            }
            throw new IOException("У трека SoundCloud нет доступного аудиопотока");
        }

        String trackAuth = image(track, "track_authorization");
        String authSuffix = trackAuth.isEmpty() ? "" : "&track_authorization=" + URLEncoder.encode(trackAuth, StandardCharsets.UTF_8);
        List<YouTubeExtractor.StreamCandidate> candidates = new ArrayList<>();
        Exception lastErr = null;
        int limit = Math.min(4, ranked.size());
        for (int i = 0; i < limit; i++) {
            SoundCloudTranscoding t = ranked.get(i);
            try {
                String streamJson = getString(t.url() + "?client_id=" + clientId + authSuffix, Map.of());
                JsonObject sj = JsonParser.parseString(streamJson).getAsJsonObject();
                String directUrl = sj.has("url") && sj.get("url").isJsonPrimitive() ? sj.get("url").getAsString() : "";
                if (!directUrl.isBlank()) {
                    boolean hls = "hls".equals(t.protocol()) || isHlsUrl(directUrl);
                    candidates.add(new YouTubeExtractor.StreamCandidate(directUrl, hls, Map.of()));
                }
            } catch (Exception e) {
                LOGGER.warn("SoundCloud transcoding {} ({}) failed: {}", t.preset(), t.protocol(), e.getMessage());
                lastErr = e;
            }
        }
        if (candidates.isEmpty()) {
            if (lastErr != null) throw lastErr;
            throw new IOException("Не удалось получить ссылку потока SoundCloud");
        }
        YouTubeExtractor.StreamCandidate chosen = candidates.get(0);
        return new StreamDescriptor(
            "soundcloud", artist, title, durationSec, 0xFF5500,
            image(track, "artwork_url").replace("-large.", "-t500x500."),
            chosen.url(), chosen.headers(), chosen.hls(), List.copyOf(candidates)
        );
    }

    private static ResolvedTrack resolveSoundCloud(String trackUrl) throws Exception {
        StreamDescriptor d = resolveSoundCloudDescriptor(trackUrl);
        final Exception[] holder = {null};
        InputStream audio = tryOpenCandidates(d.candidates(), e -> {
            LOGGER.warn("SoundCloud candidate failed: {}", e.getMessage());
            holder[0] = e;
        });
        if (audio == null) {
            if (holder[0] != null) throw holder[0];
            throw new IOException("Не удалось открыть аудиопоток SoundCloud");
        }
        return new ResolvedTrack(d.source(), d.artist(), d.title(), d.durationSec(), d.labelColor(), audio, d.artwork());
    }

    private static String scrapeSoundCloudClientId() throws Exception {
        long now = System.currentTimeMillis();
        if (!cachedSoundCloudClientId.isEmpty() && (now - cachedSoundCloudClientIdAtMs) < 30 * 60_000L) {
            return cachedSoundCloudClientId;
        }
        String html = getString("https://soundcloud.com/", Map.of());
        Matcher jsM = Pattern.compile("https://a-v2\\.sndcdn\\.com/assets/[^\"']+\\.js").matcher(html);
        String lastJs = null;
        while (jsM.find()) lastJs = jsM.group();
        if (lastJs == null) throw new IOException("Не найден JS-бандл SoundCloud");
        String js = getString(lastJs, Map.of());
        Matcher idM = Pattern.compile("client_id:\"([a-zA-Z0-9]{32})\"").matcher(js);
        if (!idM.find()) throw new IOException("Не удалось извлечь client_id SoundCloud");
        cachedSoundCloudClientId = idM.group(1);
        cachedSoundCloudClientIdAtMs = now;
        return cachedSoundCloudClientId;
    }

    private static StreamDescriptor resolveYouTubeDescriptor(String url, String cookies) throws Exception {
        YouTubeExtractor.ExtractionResult ext = YouTubeExtractor.extract(HTTP, url, cookies);
        List<YouTubeExtractor.StreamCandidate> candidates = new ArrayList<>(ext.candidates());
        if (candidates.isEmpty()) {
            candidates = YouTubeExtractor.extractFallbackCandidates(HTTP, ext.videoId(), cookies);
        }
        if (candidates.isEmpty()) {
            throw new IOException("YouTube не вернул аудиопотоки (проверьте ссылку/cookies)");
        }
        YouTubeExtractor.StreamCandidate chosen = candidates.get(0);
        return new StreamDescriptor("youtube", ext.artist(), ext.title(), ext.durationSec(), 0xFF3333,
            ext.artworkUrl(), chosen.url(), chosen.headers(), chosen.hls(), List.copyOf(candidates));
    }

    // 2. YouTube: полный порт YouTubeExtractor (VisionOS -> AndroidVR -> Web + AST signatureCipher + HLS)
    private static ResolvedTrack resolveYouTube(String url, String cookies) throws Exception {
        YouTubeExtractor.ExtractionResult ext = YouTubeExtractor.extract(HTTP, url, cookies);
        List<YouTubeExtractor.StreamCandidate> candidates = new ArrayList<>(ext.candidates());
        Exception lastErr = null;

        InputStream stream = tryOpenCandidates(candidates, e ->
            LOGGER.warn("YouTube candidate failed: {}", e.getMessage()));
        if (stream == null) {
            List<YouTubeExtractor.StreamCandidate> fallbacks =
                YouTubeExtractor.extractFallbackCandidates(HTTP, ext.videoId(), cookies);
            final Exception[] holder = {null};
            stream = tryOpenCandidates(fallbacks, e -> {
                LOGGER.warn("YouTube fallback failed: {}", e.getMessage());
                holder[0] = e;
            });
            lastErr = holder[0];
        }
        if (stream == null) {
            if (lastErr != null) throw lastErr;
            throw new IOException("YouTube не позволил загрузить аудиопоток (проверьте ссылку/cookies)");
        }
        return new ResolvedTrack("youtube", ext.artist(), ext.title(), ext.durationSec(), 0xFF3333, stream, ext.artworkUrl());
    }

    private static InputStream tryOpenCandidates(
        List<YouTubeExtractor.StreamCandidate> candidates,
        java.util.function.Consumer<Exception> onError
    ) {
        for (YouTubeExtractor.StreamCandidate c : candidates) {
            try {
                return c.hls() ? downloadHls(c.url(), c.headers()) : openStream(c.url(), c.headers());
            } catch (Exception e) {
                onError.accept(e);
            }
        }
        return null;
    }

    // 3. Яндекс Музыка: OAuth -> /download-info (codec == mp3) -> XML -> MD5 с солью (как YandexClient.cpp)
    private static StreamDescriptor resolveYandexDescriptor(String url, String token) throws Exception {
        if (token.isBlank()) throw new IllegalStateException("Нужна авторизация в Яндекс Музыке (кнопка «Аккаунты»)");
        Matcher m = Pattern.compile("track/(\\d+)").matcher(url);
        if (!m.find()) throw new IllegalArgumentException("Некорректная ссылка Яндекс Музыки");
        String trackId = m.group(1);
        Map<String, String> auth = Map.of(
            "Authorization", "OAuth " + token,
            "User-Agent", YandexAuthHelper.USER_AGENT
        );

        JsonObject meta = JsonParser.parseString(getString("https://api.music.yandex.net/tracks/" + trackId, auth))
            .getAsJsonObject().getAsJsonArray("result").get(0).getAsJsonObject();
        String title = meta.get("title").getAsString();
        StringBuilder artistSb = new StringBuilder();
        if (meta.has("artists") && meta.get("artists").isJsonArray()) {
            JsonArray arr = meta.getAsJsonArray("artists");
            for (int i = 0; i < arr.size(); i++) {
                if (i > 0) artistSb.append(", ");
                artistSb.append(arr.get(i).getAsJsonObject().get("name").getAsString());
            }
        }
        String artist = artistSb.length() > 0 ? artistSb.toString() : "Yandex";
        int durationSec = meta.get("durationMs").getAsInt() / 1000;

        JsonArray infos = JsonParser.parseString(
            getString("https://api.music.yandex.net/tracks/" + trackId + "/download-info", auth)
        ).getAsJsonObject().getAsJsonArray("result");

        String infoUrl = "";
        for (JsonElement el : infos) {
            JsonObject obj = el.getAsJsonObject();
            if (obj.has("codec") && "mp3".equals(obj.get("codec").getAsString())) {
                infoUrl = obj.get("downloadInfoUrl").getAsString();
                break;
            }
        }
        if (infoUrl.isEmpty()) {
            throw new IOException("Яндекс не вернул MP3-поток для этого трека");
        }

        String xml = getString(infoUrl, auth);
        String host = extractXml(xml, "host"), path = extractXml(xml, "path"),
               ts = extractXml(xml, "ts"), s = extractXml(xml, "s");
        if (host.isEmpty() || path.isEmpty() || ts.isEmpty() || s.isEmpty()) {
            throw new IOException("Некорректный XML-ответ загрузки Яндекса");
        }
        String sign = VkDeviceProfile.md5(YANDEX_SALT + path.substring(1) + s);
        String mp3Url = "https://" + host + "/get-mp3/" + sign + "/" + ts + path;
        String coverUri = image(meta, "coverUri");
        String artwork = coverUri.isEmpty() ? "" : "https://" + coverUri.replace("%%", "600x600");
        return new StreamDescriptor("yandex", artist, title, durationSec, 0xFFCC00, artwork, mp3Url, auth, false);
    }

    private static ResolvedTrack resolveYandex(String url, String token) throws Exception {
        StreamDescriptor d = resolveYandexDescriptor(url, token);
        return new ResolvedTrack(d.source(), d.artist(), d.title(), d.durationSec(), d.labelColor(),
            openStream(d.streamUrl(), d.headers()), d.artwork());
    }

    // 4. VK: POST + MD5 sig + v=5.87 + автопродление токена + execute fallback (как VkClient.cpp)
    private static StreamDescriptor resolveVkDescriptor(String url, TokenStore tokens) throws Exception {
        if (!tokens.hasVk()) throw new IllegalStateException("Нужна авторизация в VK (кнопка «Аккаунты»)");
        Matcher m = VK_AUDIO_RE.matcher(url);
        if (!m.find()) throw new IllegalArgumentException("Ссылка VK должна содержать audio<ownerId>_<audioId>");
        String audioId = m.group(1);

        TokenStore active = tokens;
        if (active.isVkExpired() && active.canRefreshVk()) {
            active = tryRefreshAndSaveVk(active);
        }

        JsonObject root = vkSignedPost("audio.getById", List.of(
            Map.entry("audios", audioId),
            Map.entry("access_token", active.vkToken()),
            Map.entry("v", VkDeviceProfile.API_VERSION_AUDIO),
            Map.entry("lang", "ru"),
            Map.entry("https", "1")
        ), active.vkSecret());

        if (root.has("error")) {
            int code = root.getAsJsonObject("error").get("error_code").getAsInt();
            if ((code == 5 || code == 15 || code == 27) && active.canRefreshVk()) {
                active = tryRefreshAndSaveVk(active);
                root = vkSignedPost("audio.getById", List.of(
                    Map.entry("audios", audioId),
                    Map.entry("access_token", active.vkToken()),
                    Map.entry("v", VkDeviceProfile.API_VERSION_AUDIO),
                    Map.entry("lang", "ru"),
                    Map.entry("https", "1")
                ), active.vkSecret());
            }
        }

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
            JsonObject execRoot = vkSignedPost("execute", List.of(
                Map.entry("code", "return API.audio.getById({\"audios\":\"" + audioId + "\"})[0].url;"),
                Map.entry("access_token", active.vkToken()),
                Map.entry("v", VkDeviceProfile.API_VERSION_AUDIO),
                Map.entry("lang", "ru"),
                Map.entry("https", "1")
            ), active.vkSecret());
            if (execRoot.has("response") && execRoot.get("response").isJsonPrimitive()) {
                streamUrl = execRoot.get("response").getAsString();
            }
        }

        if (streamUrl.isBlank() || streamUrl.contains("audio_api_unavailable")) {
            throw new IOException("VK не отдал поток (проверьте токен/доступность трека)");
        }

        Map<String, String> dlHeaders = Map.of("User-Agent", VkDeviceProfile.UA_AUDIO);
        String artwork = pickVkArtwork(item);
        return new StreamDescriptor("vk", artist, title, durationSec, 0x2787F5, artwork,
            streamUrl, dlHeaders, isHlsUrl(streamUrl));
    }

    private static ResolvedTrack resolveVk(String url, TokenStore tokens) throws Exception {
        StreamDescriptor d = resolveVkDescriptor(url, tokens);
        InputStream stream = d.hls() ? downloadHls(d.streamUrl(), d.headers()) : openStream(d.streamUrl(), d.headers());
        return new ResolvedTrack(d.source(), d.artist(), d.title(), d.durationSec(), d.labelColor(), stream, d.artwork());
    }

    private static TokenStore tryRefreshAndSaveVk(TokenStore current) {
        if (!current.vkSecret().isBlank()) {
            VkAuthClient.RefreshResult rr = VkAuthClient.refreshToken(current.vkSecret());
            if (rr.ok()) {
                TokenStore updated = current.withRefreshedVkToken(rr.accessToken(), rr.expiresAt());
                try { updated.save(); } catch (IOException ignored) {}
                return updated;
            }
        }
        if (!current.vkWebCookies().isBlank()) {
            VkAuthClient.WebRefreshResult wr = VkAuthClient.refreshTokenFromWebCookies(current.vkWebCookies());
            if (wr.ok()) {
                TokenStore updated = current.withRefreshedVkToken(
                    wr.accessToken(), wr.expiresAt(), wr.updatedCookiesJson()
                );
                try { updated.save(); } catch (IOException ignored) {}
                return updated;
            }
        }
        return current;
    }

    private static JsonObject vkSignedPost(
        String method, List<Map.Entry<String, String>> orderedParams, String secret
    ) throws Exception {
        String sig = (secret != null && !secret.isBlank())
            ? VkDeviceProfile.calculateSig(method, orderedParams, secret) : "";
        Map<String, String> form = new LinkedHashMap<>();
        for (var e : orderedParams) form.put(e.getKey(), e.getValue());
        if (!sig.isEmpty()) form.put("sig", sig);

        HttpRequest req = HttpRequest.newBuilder(URI.create(VkDeviceProfile.API_BASE + "/method/" + method))
            .timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("User-Agent", VkDeviceProfile.UA_AUDIO)
            .header("x-vk-android-client", "new")
            .header("x-screen", "nowhere")
            .POST(HttpRequest.BodyPublishers.ofString(VkAuthClient.encodeForm(form)))
            .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IOException("VK HTTP " + resp.statusCode());
        }
        return JsonParser.parseString(resp.body()).getAsJsonObject();
    }

    private static String pickVkArtwork(JsonObject item) {
        String[] keys = {"photo_1200", "photo_600", "photo_300", "photo_135", "photo_68"};
        for (String key : keys) {
            String v = image(item, "album", "thumb", key);
            if (!v.isEmpty()) return normalizeHttps(v);
        }
        for (String key : keys) {
            String v = image(item, "thumb", key);
            if (!v.isEmpty()) return normalizeHttps(v);
        }
        for (String key : keys) {
            String v = image(item, "photo", key);
            if (!v.isEmpty()) return normalizeHttps(v);
        }
        return "";
    }

    private static String normalizeHttps(String url) {
        if (url != null && url.startsWith("http://")) {
            return "https://" + url.substring("http://".length());
        }
        return url == null ? "" : url;
    }

    /** Потоковый загрузчик HLS: качает по 3 сегмента параллельно, расшифровывает AES-128 и демуксит TS/fMP4 на лету. */
    public static InputStream openHlsStreaming(String m3u8Url, Map<String, String> headers) throws Exception {
        String playlist = getString(m3u8Url, headers);
        URI baseUri = URI.create(m3u8Url);

        if (playlist.contains("#EXT-X-STREAM-INF") || playlist.contains("#EXT-X-MEDIA:TYPE=AUDIO")) {
            String subUrl = pickAudioVariantUrl(playlist, baseUri);
            if (subUrl == null) throw new IOException("Не найден аудио-вариант в мастер-плейлисте HLS");
            m3u8Url = subUrl;
            baseUri = URI.create(m3u8Url);
            playlist = getString(m3u8Url, headers);
        }

        record HlsSegSpec(String url, byte[] aesKey, byte[] iv, byte[] initMap) {}
        List<HlsSegSpec> specs = new ArrayList<>();
        Map<String, byte[]> keyCache = new HashMap<>();
        byte[] currentKey = null;
        byte[] explicitIv = null;
        byte[] initMap = null;
        long seq = 0;

        for (String rawLine : playlist.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:")) {
                seq = Long.parseLong(line.substring("#EXT-X-MEDIA-SEQUENCE:".length()).trim());
            } else if (line.startsWith("#EXT-X-MAP:")) {
                Matcher um = Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
                if (um.find()) {
                    initMap = downloadBytesLimited(baseUri.resolve(um.group(1)).toString(), headers, 0);
                }
            } else if (line.startsWith("#EXT-X-KEY:")) {
                if (line.contains("METHOD=SAMPLE-AES")) {
                    throw new IOException("HLS-поток защищён DRM (SAMPLE-AES) и не поддерживается");
                }
                if (line.contains("METHOD=AES-128")) {
                    Matcher km = Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
                    if (km.find()) {
                        String keyUrl = baseUri.resolve(km.group(1)).toString();
                        currentKey = keyCache.get(keyUrl);
                        if (currentKey == null) {
                            currentKey = downloadBytesLimited(keyUrl, headers, 0);
                            keyCache.put(keyUrl, currentKey);
                        }
                    }
                    Matcher ivm = Pattern.compile("IV=0x([0-9a-fA-F]{1,32})").matcher(line);
                    explicitIv = ivm.find() ? parseHexIv(ivm.group(1)) : null;
                } else if (line.contains("METHOD=NONE")) {
                    currentKey = null;
                    explicitIv = null;
                }
            } else if (!line.startsWith("#")) {
                byte[] iv = currentKey != null ? ((explicitIv != null) ? explicitIv : seqToIv(seq)) : null;
                specs.add(new HlsSegSpec(baseUri.resolve(line).toString(), currentKey, iv, initMap));
                seq++;
            }
        }
        if (specs.isEmpty()) {
            throw new IOException("HLS-плейлист не содержит сегментов");
        }

        final int prefetchWindow = 3;
        return new InputStream() {
            private final java.util.ArrayDeque<java.util.concurrent.CompletableFuture<byte[]>> inFlight = new java.util.ArrayDeque<>();
            private int nextSubmitted = 0;
            private byte[] cur;
            private int curPos;
            private volatile boolean closed;

            {
                scheduleUpToWindow();
            }

            private void scheduleUpToWindow() {
                while (!closed && nextSubmitted < specs.size() && inFlight.size() < prefetchWindow) {
                    final HlsSegSpec spec = specs.get(nextSubmitted++);
                    var fut = new java.util.concurrent.CompletableFuture<byte[]>();
                    inFlight.addLast(fut);
                    com.customdiscs.audio.AudioExecutors.IO_EXECUTOR.submit(() -> {
                        if (closed) {
                            fut.cancel(true);
                            return;
                        }
                        long segStart = com.customdiscs.audio.PerfMonitor.start();
                        try {
                            byte[] seg = downloadBytesLimited(spec.url(), headers, 0);
                            if (spec.aesKey() != null) {
                                Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
                                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(spec.aesKey(), "AES"),
                                    new IvParameterSpec(spec.iv()));
                                seg = cipher.doFinal(seg);
                            }
                            byte[] elementary;
                            if (spec.initMap() != null) {
                                byte[] combined = new byte[spec.initMap().length + seg.length];
                                System.arraycopy(spec.initMap(), 0, combined, 0, spec.initMap().length);
                                System.arraycopy(seg, 0, combined, spec.initMap().length, seg.length);
                                elementary = com.customdiscs.audio.MpegTsAndFmp4Demuxer.demuxFmp4ToAdts(combined);
                            } else if (com.customdiscs.audio.MpegTsAndFmp4Demuxer.isMpegTs(seg)) {
                                elementary = com.customdiscs.audio.MpegTsAndFmp4Demuxer.demuxMpegTs(seg);
                            } else {
                                elementary = seg;
                            }
                            com.customdiscs.audio.PerfMonitor.check("hls-segment", segStart, 400.0,
                                "bytes=" + elementary.length);
                            fut.complete(elementary);
                        } catch (Exception e) {
                            fut.completeExceptionally(e);
                        }
                    });
                }
            }

            private boolean ensureCurrent() throws IOException {
                while ((cur == null || curPos >= cur.length) && !closed) {
                    scheduleUpToWindow();
                    var next = inFlight.pollFirst();
                    if (next == null) return false;
                    try {
                        cur = next.get();
                        curPos = 0;
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Загрузка HLS прервана", e);
                    } catch (java.util.concurrent.ExecutionException e) {
                        Throwable c = e.getCause();
                        throw c instanceof IOException io ? io : new IOException("Ошибка сегмента HLS: " + c.getMessage(), c);
                    }
                    scheduleUpToWindow();
                }
                return !closed && cur != null && curPos < cur.length;
            }

            @Override
            public int read() throws IOException {
                if (!ensureCurrent()) return -1;
                return cur[curPos++] & 0xFF;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                if (len <= 0) return 0;
                if (!ensureCurrent()) return -1;
                int take = Math.min(len, cur.length - curPos);
                System.arraycopy(cur, curPos, b, off, take);
                curPos += take;
                return take;
            }

            @Override
            public void close() {
                closed = true;
                while (!inFlight.isEmpty()) {
                    inFlight.pollFirst().cancel(true);
                }
            }
        };
    }

    /** Универсальный загрузчик HLS: мастер-плейлисты, #EXT-X-MAP (fMP4), #EXT-X-MEDIA-SEQUENCE, AES-128-CBC + IV */
    private static InputStream downloadHls(String m3u8Url, Map<String, String> headers) throws Exception {
        String playlist = getString(m3u8Url, headers);
        URI baseUri = URI.create(m3u8Url);

        if (playlist.contains("#EXT-X-STREAM-INF") || playlist.contains("#EXT-X-MEDIA:TYPE=AUDIO")) {
            String subUrl = pickAudioVariantUrl(playlist, baseUri);
            if (subUrl == null) throw new IOException("Не найден аудио-вариант в мастер-плейлисте HLS");
            m3u8Url = subUrl;
            baseUri = URI.create(m3u8Url);
            playlist = getString(m3u8Url, headers);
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
                    byte[] initSeg = downloadBytesLimited(baseUri.resolve(um.group(1)).toString(), headers, merged.size());
                    merged.write(initSeg);
                }
            } else if (line.startsWith("#EXT-X-KEY:")) {
                if (line.contains("METHOD=SAMPLE-AES")) {
                    throw new IOException("HLS-поток защищён DRM (SAMPLE-AES) и не поддерживается");
                }
                if (line.contains("METHOD=AES-128")) {
                    Matcher km = Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
                    if (km.find()) {
                        aesKey = downloadBytesLimited(baseUri.resolve(km.group(1)).toString(), headers, 0);
                    }
                    Matcher ivm = Pattern.compile("IV=0x([0-9a-fA-F]{1,32})").matcher(line);
                    explicitIv = ivm.find() ? parseHexIv(ivm.group(1)) : null;
                } else if (line.contains("METHOD=NONE")) {
                    aesKey = null;
                    explicitIv = null;
                }
            } else if (!line.startsWith("#")) {
                String segUrl = baseUri.resolve(line).toString();
                byte[] seg = downloadBytesLimited(segUrl, headers, merged.size());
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
        String ytAudio = YouTubeExtractor.extractAudioUrlFromMasterManifest(master);
        if (!ytAudio.isEmpty()) return baseUri.resolve(ytAudio).toString();
        String[] lines = master.split("\\r?\\n");
        String bestUrl = null;
        int bestScore = Integer.MIN_VALUE;
        String currentInf = null;
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                currentInf = line.toLowerCase(Locale.ROOT);
            } else if (currentInf != null && !line.isEmpty() && !line.startsWith("#")) {
                int score = 0;
                if (currentInf.contains("opus")) score -= 100;
                if (currentInf.contains("mp4a")) score += 50;
                if (currentInf.contains("mp3") || currentInf.contains("mp4a.40.34")) score += 40;
                if (score > bestScore) {
                    bestScore = score;
                    bestUrl = baseUri.resolve(line).toString();
                }
                currentInf = null;
            }
        }
        return bestUrl;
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

    private static InputStream openSpoolingStream(String url, Map<String, String> headers) throws IOException {
        return new ResumableSpoolInputStream(rangeStart -> {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30));
            headers.forEach(b::header);
            if (rangeStart > 0L) {
                b.header("Range", "bytes=" + rangeStart + "-");
            }
            HttpResponse<InputStream> resp;
            try {
                resp = HTTP.send(b.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("Загрузка аудио прервана", ie);
            }
            int code = resp.statusCode();
            if (code < 200 || code >= 300) {
                try { resp.body().close(); } catch (IOException ignored) {}
                throw new IOException("HTTP " + code + " при загрузке аудио");
            }
            long contentLen = resp.headers().firstValueAsLong("Content-Length").orElse(-1L);
            boolean partial = (code == 206);
            long totalLen = -1L;
            if (partial) {
                String cr = resp.headers().firstValue("Content-Range").orElse("");
                int slash = cr.lastIndexOf('/');
                if (slash >= 0 && slash + 1 < cr.length()) {
                    try {
                        totalLen = Long.parseLong(cr.substring(slash + 1).trim());
                    } catch (NumberFormatException ignored) {}
                }
            } else if (contentLen > 0L) {
                totalLen = contentLen;
            }
            return new ResumableSpoolInputStream.Response(resp.body(), contentLen, partial, totalLen);
        }, MAX_HLS_BYTES);
    }

    private static InputStream openStream(String url, Map<String, String> headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30));
        headers.forEach(b::header);
        HttpResponse<InputStream> resp = HTTP.send(b.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            resp.body().close();
            throw new IOException("HTTP " + resp.statusCode() + " при загрузке аудио");
        }
        return resp.body();
    }

    private static byte[] downloadBytesLimited(String url, Map<String, String> headers, int alreadyLoaded) throws Exception {
        try (InputStream in = openStream(url, headers)) {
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
}
