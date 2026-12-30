package com.customdiscs.services;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.script.ScriptEngine;
import javax.script.ScriptEngineManager;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Порт YouTubeExtractor.cpp + YouTubePoTokenGenerator.cpp + SAPISIDHASH из YouTubeClient.cpp:
 * 1) Кэширует base.js и visitorData со страницы /embed/<videoId>
 * 2) Клиенты: VISIONOS (1.02) -> ANDROID_VR -> WEB (с poToken и visitorData)
 * 3) Приоритет потоков: HLS (itag 234 -> 233 -> любой audio) -> direct (140 -> 251 -> audio/* -> 18 cross-link)
 * 4) Чистый Java AST-декодер signatureCipher (REVERSE / SLICE / SWAP) + опциональный ScriptEngine для n-token
 * 5) Возвращает список кандидатов с правильным User-Agent / Origin для обхода HTTP 403 при загрузке.
 */
public final class YouTubeExtractor {
    private static final String UA_CHROME =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36";
    private static final String UA_IOS =
        "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)";
    private static final String UA_ANDROID =
        "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip";
    private static final String UA_VISIONOS =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15";
    private static final String UA_ANDROID_VR =
        "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";
    private static final String PO_TOKEN_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final Pattern VIDEO_ID_RE = Pattern.compile("(?:[?&]v=|youtu\\.be/|shorts/|embed/|live/)([A-Za-z0-9_-]{11})");
    private static final Pattern VISITOR_RE = Pattern.compile("(?:VISITOR_DATA|\"visitorData\")\\s*[:=]\\s*\"([^\"]+)\"");
    private static final Pattern BASE_JS_RE = Pattern.compile("(/s/player/[^\"']+base\\.js)");
    private static final Pattern SIG_FUNC_RE1 = Pattern.compile("\\b[a-zA-Z0-9_$]+\\s*&&\\s*[a-zA-Z0-9_$]+\\.set\\([^,]+\\s*,\\s*encodeURIComponent\\s*\\(\\s*([a-zA-Z0-9_$]+)\\(");
    private static final Pattern SIG_FUNC_RE2 = Pattern.compile("([a-zA-Z0-9_$]+)\\s*=\\s*function\\s*\\(\\s*a\\s*\\)\\s*\\{\\s*a\\s*=\\s*a\\.split\\(\\s*\"\"\\s*\\)");
    private static final Pattern CALL_RE = Pattern.compile("([a-zA-Z0-9_$]+)\\.([a-zA-Z0-9_$]+)\\s*\\(\\s*[a-zA-Z0-9_$]+\\s*(?:,\\s*(\\d+))?\\s*\\)");
    private static final Pattern METHOD_DEF_RE = Pattern.compile("([a-zA-Z0-9_$]+)\\s*:\\s*function\\s*\\([^)]*\\)\\s*\\{([^}]+)}");
    private static final Pattern URI_ATTR_RE = Pattern.compile("URI=\"([^\"]+)\"");
    private static final Pattern GROUP_ATTR_RE = Pattern.compile("GROUP-ID=\"([^\"]+)\"");
    private static final Pattern SAPISID_RE = Pattern.compile("(?:^|;\\s*)(?:SAPISID|__Secure-3PAPISID|__Secure-1PAPISID)=([^;\\s]+)");

    private static volatile String cachedBaseJs = "";
    private static volatile String cachedBaseJsUrl = "";
    private static volatile String cachedVisitorData = "";

    public record StreamCandidate(String url, boolean hls, Map<String, String> headers) {}

    public record ExtractionResult(
        String videoId,
        String artist,
        String title,
        int durationSec,
        String artworkUrl,
        List<StreamCandidate> candidates
    ) {}

    public enum OpType { REVERSE, SLICE, SWAP }
    public record CipherOp(OpType type, int arg) {}

    private YouTubeExtractor() {}

    public static String extractVideoId(String url) {
        if (url == null) return null;
        Matcher m = VIDEO_ID_RE.matcher(url.trim());
        return m.find() ? m.group(1) : null;
    }

    /**
     * Принимает:
     * 1) путь к локальному cookies.txt (Netscape format),
     * 2) содержимое Netscape cookies.txt,
     * 3) готовую строку Cookie header ("SAPISID=...; SID=...").
     * Возвращает компактную строку Cookie header для youtube.com.
     */
    public static String normalizeCookiesInput(String rawInput) {
        if (rawInput == null) return "";
        String trimmed = rawInput.startsWith("\uFEFF") ? rawInput.substring(1).trim() : rawInput.trim();
        if (trimmed.isEmpty()) return "";

        String content = trimmed;
        String candidatePath = stripQuotes(trimmed);
        if (!candidatePath.contains("\n") && !candidatePath.contains(";")) {
            try {
                Path p = Path.of(candidatePath);
                if (Files.isRegularFile(p)) {
                    content = Files.readString(p, StandardCharsets.UTF_8);
                }
            } catch (Exception ignored) {
                // Не путь к файлу — трактуем как строку cookies
            }
        }

        if (content.startsWith("# Netscape") || content.contains("\tTRUE\t") || content.contains("\tFALSE\t")) {
            return parseNetscapeCookies(content);
        }
        if (content.regionMatches(true, 0, "Cookie:", 0, 7)) {
            content = content.substring(7).trim();
        }
        return content.replace("\r", "").replace("\n", "; ").trim();
    }

    public static String parseNetscapeCookies(String netscapeText) {
        if (netscapeText == null || netscapeText.isBlank()) return "";
        long nowSec = Instant.now().getEpochSecond();
        Map<String, String> cookies = new LinkedHashMap<>();
        Set<String> ytPreferred = new HashSet<>();

        for (String rawLine : netscapeText.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#HttpOnly_")) {
                line = line.substring("#HttpOnly_".length());
            } else if (line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\t");
            if (parts.length < 7) continue;

            String domain = parts[0].trim().toLowerCase(Locale.ROOT);
            boolean isYt = domain.equals("youtube.com") || domain.endsWith(".youtube.com");
            boolean isGoogle = domain.equals("google.com") || domain.endsWith(".google.com");
            if (!isYt && !isGoogle) continue;

            try {
                long expires = Long.parseLong(parts[4].trim());
                if (expires > 0 && expires < nowSec) continue;
            } catch (NumberFormatException ignored) {}

            String name = parts[5].trim();
            String value = parts[6].trim();
            if (name.isEmpty()) continue;
            if (isYt || !ytPreferred.contains(name)) {
                cookies.put(name, value);
                if (isYt) ytPreferred.add(name);
            }
        }

        StringBuilder sb = new StringBuilder();
        for (var e : cookies.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    public static int countCookiePairs(String cookieHeader) {
        if (cookieHeader == null || cookieHeader.isBlank()) return 0;
        int count = 0;
        for (String part : cookieHeader.split(";")) {
            if (part.indexOf('=') > 0) count++;
        }
        return count;
    }

    public static boolean looksLikeFilePath(String rawInput) {
        if (rawInput == null) return false;
        String s = stripQuotes(rawInput.trim());
        return !s.contains("=") && !s.contains("\n") && (s.endsWith(".txt") || s.contains(":\\") || s.startsWith("/"));
    }

    private static String stripQuotes(String s) {
        if (s.length() >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    public static ExtractionResult extract(HttpClient http, String url, String cookies) throws Exception {
        String videoId = extractVideoId(url);
        if (videoId == null) {
            throw new IllegalArgumentException("Не удалось извлечь videoId из ссылки YouTube");
        }

        // Шаг 1: base.js и visitorData (кэшируются между запросами)
        ensureBaseJs(http, videoId);
        String baseJs = cachedBaseJs;
        String visitorData = cachedVisitorData;
        String cleanCookies = normalizeCookiesInput(cookies);

        List<StreamCandidate> allCandidates = new ArrayList<>();
        String title = videoId;
        String artist = "YouTube";
        int durationSec = 0;
        String artwork = "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg";
        String lastError = "Поток YouTube недоступен";

        // Шаг 2: IOS -> ANDROID (прямой M4A itag 140 без кук/n-token/poToken) -> VISIONOS -> ANDROID_VR -> WEB
        String[] clientOrder = {"IOS", "ANDROID", "VISIONOS", "ANDROID_VR", "WEB"};
        for (String clientKey : clientOrder) {
            try {
                JsonObject resp = requestPlayer(http, clientKey, videoId, visitorData, cleanCookies);
                JsonObject details = getObj(resp, "videoDetails");
                if (details != null) {
                    if (title.equals(videoId)) title = getStr(details, "title", title);
                    if (artist.equals("YouTube")) artist = getStr(details, "author", artist);
                    if (durationSec <= 0) {
                        durationSec = parseIntSafe(getStr(details, "lengthSeconds", "0"), 0);
                    }
                    String thumb = pickBestThumbnail(details);
                    if (!thumb.isEmpty()) artwork = thumb;
                }

                JsonObject pStatus = getObj(resp, "playabilityStatus");
                if (pStatus != null) {
                    String status = getStr(pStatus, "status", "OK");
                    if (!"OK".equals(status)) {
                        String reason = getStr(pStatus, "reason", status);
                        lastError = "YouTube (" + clientKey + "): " + reason;
                        continue;
                    }
                }

                JsonObject streaming = getObj(resp, "streamingData");
                if (streaming == null) {
                    lastError = "YouTube (" + clientKey + "): отсутствует streamingData";
                    continue;
                }

                Map<String, String> dlHeaders = downloadHeadersFor(clientKey, cleanCookies);
                List<StreamCandidate> found = collectCandidates(http, streaming, baseJs, dlHeaders);
                if (!found.isEmpty()) {
                    allCandidates.addAll(found);
                    // Возвращаем найденных кандидатов сразу, чтобы ускорить старт;
                    // при HTTP 403 вызывающая сторона доберёт резерв через extractFallbackCandidates.
                    return new ExtractionResult(videoId, artist, title, durationSec, artwork, allCandidates);
                } else {
                    lastError = "YouTube (" + clientKey + "): не найдены аудиоформаты";
                }
            } catch (Exception e) {
                lastError = "YouTube (" + clientKey + "): " + e.getMessage();
            }
        }

        if (allCandidates.isEmpty()) {
            throw new java.io.IOException(lastError);
        }
        return new ExtractionResult(videoId, artist, title, durationSec, artwork, allCandidates);
    }

    /** Дополнительные кандидаты из ANDROID_VR/WEB, если первые кандидаты вернули HTTP 403. */
    public static List<StreamCandidate> extractFallbackCandidates(HttpClient http, String videoId, String cookies) {
        List<StreamCandidate> result = new ArrayList<>();
        String baseJs = cachedBaseJs;
        String visitorData = cachedVisitorData;
        String cleanCookies = normalizeCookiesInput(cookies);
        for (String clientKey : new String[]{"ANDROID", "VISIONOS", "ANDROID_VR", "WEB"}) {
            try {
                JsonObject resp = requestPlayer(http, clientKey, videoId, visitorData, cleanCookies);
                JsonObject pStatus = getObj(resp, "playabilityStatus");
                if (pStatus != null && !"OK".equals(getStr(pStatus, "status", "OK"))) continue;
                JsonObject streaming = getObj(resp, "streamingData");
                if (streaming == null) continue;
                result.addAll(collectCandidates(http, streaming, baseJs, downloadHeadersFor(clientKey, cleanCookies)));
            } catch (Exception ignored) {}
        }
        return result;
    }

    private static void ensureBaseJs(HttpClient http, String videoId) {
        if (!cachedBaseJs.isEmpty() && !cachedVisitorData.isEmpty()) return;
        try {
            HttpRequest embedReq = HttpRequest.newBuilder(URI.create("https://www.youtube.com/embed/" + videoId))
                .timeout(Duration.ofSeconds(10))
                .header("User-Agent", UA_CHROME)
                .GET().build();
            HttpResponse<String> resp = http.send(embedReq, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) return;
            String html = resp.body();

            Matcher vm = VISITOR_RE.matcher(html);
            if (vm.find()) {
                cachedVisitorData = vm.group(1);
            }
            Matcher jm = BASE_JS_RE.matcher(html);
            if (!jm.find()) return;
            String jsUrl = "https://www.youtube.com" + jm.group(1).replace("\\/", "/");
            if (!cachedBaseJs.isEmpty() && jsUrl.equals(cachedBaseJsUrl)) return;

            HttpRequest jsReq = HttpRequest.newBuilder(URI.create(jsUrl))
                .timeout(Duration.ofSeconds(15))
                .header("User-Agent", UA_CHROME)
                .GET().build();
            HttpResponse<String> jsResp = http.send(jsReq, HttpResponse.BodyHandlers.ofString());
            if (jsResp.statusCode() >= 200 && jsResp.statusCode() < 300 && !jsResp.body().isEmpty()) {
                cachedBaseJs = jsResp.body();
                cachedBaseJsUrl = jsUrl;
            }
        } catch (Exception ignored) {}
    }

    private static JsonObject requestPlayer(
        HttpClient http, String clientKey, String videoId, String visitorData, String cookies
    ) throws Exception {
        JsonObject clientObj = new JsonObject();
        JsonObject playbackContext = new JsonObject();
        JsonObject contentPlayback = new JsonObject();
        contentPlayback.addProperty("html5Preference", "HTML5_PREF_WANTS");
        playbackContext.add("contentPlaybackContext", contentPlayback);

        HttpRequest.Builder req = HttpRequest.newBuilder(
            URI.create("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
        )
            .timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/json")
            .header("Origin", "https://www.youtube.com");

        switch (clientKey) {
            case "IOS" -> {
                clientObj.addProperty("clientName", "IOS");
                clientObj.addProperty("clientVersion", "20.10.4");
                clientObj.addProperty("deviceMake", "Apple");
                clientObj.addProperty("deviceModel", "iPhone16,2");
                clientObj.addProperty("osName", "iPhone");
                clientObj.addProperty("osVersion", "18.3.2.22D82");
                clientObj.addProperty("hl", "en");
                clientObj.addProperty("gl", "US");
                req.header("X-Youtube-Client-Name", "5");
                req.header("X-Youtube-Client-Version", "20.10.4");
                req.header("User-Agent", UA_IOS);
            }
            case "ANDROID" -> {
                clientObj.addProperty("clientName", "ANDROID");
                clientObj.addProperty("clientVersion", "20.10.38");
                clientObj.addProperty("androidSdkVersion", 34);
                clientObj.addProperty("osName", "Android");
                clientObj.addProperty("osVersion", "14");
                clientObj.addProperty("hl", "en");
                clientObj.addProperty("gl", "US");
                req.header("X-Youtube-Client-Name", "3");
                req.header("X-Youtube-Client-Version", "20.10.38");
                req.header("User-Agent", UA_ANDROID);
            }
            case "VISIONOS" -> {
                clientObj.addProperty("clientName", "VISIONOS");
                clientObj.addProperty("clientVersion", "1.02");
                clientObj.addProperty("deviceMake", "Apple");
                clientObj.addProperty("deviceModel", "RealityDevice17,1");
                clientObj.addProperty("userAgent", UA_VISIONOS);
                clientObj.addProperty("osName", "visionOS");
                clientObj.addProperty("osVersion", "26.5.23O471");
                clientObj.addProperty("hl", "en");
                clientObj.addProperty("timeZone", "UTC");
                clientObj.addProperty("utcOffsetMinutes", 0);
                contentPlayback.addProperty("signatureTimestamp", 20702);
                req.header("X-Youtube-Client-Name", "101");
                req.header("X-Youtube-Client-Version", "1.02");
                req.header("User-Agent", UA_VISIONOS);
                if (!visitorData.isEmpty()) req.header("X-Goog-Visitor-Id", visitorData);
            }
            case "ANDROID_VR" -> {
                clientObj.addProperty("clientName", "ANDROID_VR");
                clientObj.addProperty("clientVersion", "1.60.19");
                clientObj.addProperty("deviceMake", "Oculus");
                clientObj.addProperty("deviceModel", "Quest 3");
                clientObj.addProperty("androidSdkVersion", 32);
                clientObj.addProperty("osName", "Android");
                clientObj.addProperty("osVersion", "12L");
                clientObj.addProperty("hl", "en");
                req.header("X-Youtube-Client-Name", "28");
                req.header("X-Youtube-Client-Version", "1.60.19");
                req.header("User-Agent", UA_ANDROID_VR);
            }
            default -> {
                clientObj.addProperty("hl", "en");
                clientObj.addProperty("gl", "US");
                clientObj.addProperty("clientName", "WEB");
                clientObj.addProperty("clientVersion", "2.20250101.00.00");
                if (!visitorData.isEmpty()) clientObj.addProperty("visitorData", visitorData);
                JsonObject integrity = new JsonObject();
                integrity.addProperty("poToken", generateWebPoTokenFallback());
                clientObj.add("serviceIntegrityDimensions", integrity);
                clientObj.addProperty("originalUrl", "https://www.youtube.com/watch?v=" + videoId);
                req.header("User-Agent", UA_CHROME);
                req.header("Referer", "https://www.youtube.com/");
                req.header("X-YouTube-Client-Name", "1");
                req.header("X-YouTube-Client-Version", "2.20250101.00.00");
            }
        }

        // Cookies и SAPISIDHASH отправляем только WEB-клиенту: мобильные VISIONOS/ANDROID_VR
        // работают без кук, а подмешивание Cookie часто вызывает HTTP 403 на googlevideo.com.
        if ("WEB".equals(clientKey) && !cookies.isEmpty()) {
            req.header("Cookie", cookies);
            String sapisidAuth = generateSapisidHash(cookies, "https://www.youtube.com");
            if (!sapisidAuth.isEmpty()) {
                req.header("Authorization", sapisidAuth);
            }
        }

        JsonObject context = new JsonObject();
        context.add("client", clientObj);

        JsonObject body = new JsonObject();
        body.add("context", context);
        body.addProperty("videoId", videoId);
        body.add("playbackContext", playbackContext);
        body.addProperty("contentCheckOk", true);
        body.addProperty("racyCheckOk", true);

        HttpResponse<String> resp = http.send(
            req.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),
            HttpResponse.BodyHandlers.ofString()
        );
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new java.io.IOException("HTTP " + resp.statusCode());
        }
        return JsonParser.parseString(resp.body()).getAsJsonObject();
    }

    public static Map<String, String> downloadHeadersFor(String clientKey, String cookies) {
        if ("IOS".equals(clientKey)) {
            return Map.of("User-Agent", UA_IOS);
        }
        if ("ANDROID".equals(clientKey)) {
            return Map.of("User-Agent", UA_ANDROID);
        }
        Map<String, String> h = new LinkedHashMap<>();
        String ua = switch (clientKey) {
            case "VISIONOS" -> UA_VISIONOS;
            case "ANDROID_VR" -> UA_ANDROID_VR;
            default -> UA_CHROME;
        };
        h.put("User-Agent", ua);
        h.put("Origin", "https://www.youtube.com");
        h.put("Referer", "https://www.youtube.com/");
        if ("WEB".equals(clientKey) && !cookies.isEmpty()) {
            h.put("Cookie", cookies);
        }
        return h;
    }

    private static List<StreamCandidate> collectCandidates(
        HttpClient http, JsonObject streaming, String baseJs, Map<String, String> headers
    ) {
        List<StreamCandidate> list = new ArrayList<>();

        // 1. Приоритет 1: прямые форматы M4A (itag 140) — быстрее и компактнее HLS, без сегментных 403.
        //    Но также сразу добавляем HLS (itag 234/233) как мгновенный резерв при HTTP 403.
        List<StreamCandidate> hlsCandidates = new ArrayList<>();
        if (streaming.has("hlsManifestUrl") && streaming.get("hlsManifestUrl").isJsonPrimitive()) {
            String hlsUrl = streaming.get("hlsManifestUrl").getAsString();
            try {
                HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(hlsUrl)).timeout(Duration.ofSeconds(10));
                headers.forEach(b::header);
                HttpResponse<String> r = http.send(b.GET().build(), HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() >= 200 && r.statusCode() < 300) {
                    String audioManifest = extractAudioUrlFromMasterManifest(r.body());
                    if (!audioManifest.isEmpty()) {
                        hlsCandidates.add(new StreamCandidate(audioManifest, true, headers));
                    }
                }
            } catch (Exception ignored) {}
        }

        // 2. Разбор adaptiveFormats и formats (приоритет: 140 -> другие audio/mp4 -> 251 -> audio/* -> 18 cross-link)
        JsonArray adaptive = getArr(streaming, "adaptiveFormats");
        JsonArray formats = getArr(streaming, "formats");
        JsonObject itag140 = null, otherM4a = null, itag18 = null;

        if (adaptive != null) {
            for (JsonElement el : adaptive) {
                if (!el.isJsonObject()) continue;
                JsonObject f = el.getAsJsonObject();
                int itag = getInt(f, "itag", -1);
                String mime = getStr(f, "mimeType", "");
                if (itag == 140 && itag140 == null) itag140 = f;
                else if (otherM4a == null && (itag == 141 || itag == 139 || mime.startsWith("audio/mp4"))) otherM4a = f;
            }
        }
        if (formats != null) {
            for (JsonElement el : formats) {
                if (!el.isJsonObject()) continue;
                JsonObject f = el.getAsJsonObject();
                if (getInt(f, "itag", -1) == 18 && itag18 == null) itag18 = f;
            }
        }

        // Приоритет HLS (itag 234/233) первым: не зависит от JS n-token и poToken на Java 21 (обходит HTTP 403).
        list.addAll(hlsCandidates);
        for (JsonObject fmt : new JsonObject[]{itag140, otherM4a}) {
            if (fmt == null) continue;
            String url = resolveFormatUrl(fmt, baseJs);
            if (!url.isEmpty()) {
                list.add(new StreamCandidate(url, false, headers));
            }
        }
        if (itag18 != null) {
            String url = resolveFormatUrl(itag18, baseJs);
            if (!url.isEmpty()) {
                String audioCross = url.replaceAll("&itag=\\d+", "&itag=140").replace("mime=video", "mime=audio");
                list.add(new StreamCandidate(audioCross, false, headers));
            }
        }
        return list;
    }

    private static String resolveFormatUrl(JsonObject format, String baseJs) {
        String streamUrl = "";
        if (format.has("url") && format.get("url").isJsonPrimitive()) {
            streamUrl = format.get("url").getAsString();
        } else if (format.has("signatureCipher") && format.get("signatureCipher").isJsonPrimitive()) {
            streamUrl = decryptSignature(format.get("signatureCipher").getAsString(), baseJs);
        } else if (format.has("cipher") && format.get("cipher").isJsonPrimitive()) {
            streamUrl = decryptSignature(format.get("cipher").getAsString(), baseJs);
        }
        if (streamUrl.isEmpty()) return "";
        return applyNTokenTransform(streamUrl, baseJs);
    }

    /** Извлекает audio sub-manifest из мастер-плейлиста HLS (приоритет itag 234 -> 233 -> любой). */
    public static String extractAudioUrlFromMasterManifest(String manifest) {
        String fallback = "";
        for (String rawLine : manifest.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (!line.startsWith("#EXT-X-MEDIA:") || !line.contains("TYPE=AUDIO")) continue;
            Matcher um = URI_ATTR_RE.matcher(line);
            if (!um.find()) continue;
            String uri = um.group(1);
            Matcher gm = GROUP_ATTR_RE.matcher(line);
            String groupId = gm.find() ? gm.group(1) : "";
            if ("234".equals(groupId) || uri.contains("/itag/234/")) return uri;
            if (fallback.isEmpty()) fallback = uri;
        }
        return fallback;
    }

    /** Расшифровка signatureCipher чистым Java AST-парсером (порт YouTubeExtractor::decryptSignature). */
    public static String decryptSignature(String signatureCipher, String baseJs) {
        Map<String, String> q = parseQuery(signatureCipher);
        String s = q.getOrDefault("s", "");
        String sp = q.getOrDefault("sp", "sig");
        String rawUrl = q.getOrDefault("url", "");
        if (sp.isEmpty()) sp = "sig";
        if (s.isEmpty() || rawUrl.isEmpty()) return "";

        List<CipherOp> ops = parseCipherOperations(baseJs);
        String deciphered = !ops.isEmpty() ? executeCipherOperations(s, ops) : s;
        return rawUrl + "&" + sp + "=" + urlEncode(deciphered);
    }

    /** Парсинг операций расшифровки сигнатуры из base.js (аналог yt-dlp / YouTubeExtractor.cpp). */
    public static List<CipherOp> parseCipherOperations(String baseJs) {
        List<CipherOp> operations = new ArrayList<>();
        if (baseJs == null || baseJs.isEmpty()) return operations;

        String funcBody = findCipherFunctionBody(baseJs);
        if (funcBody.isEmpty()) return operations;

        Matcher firstCall = CALL_RE.matcher(funcBody);
        if (!firstCall.find()) return operations;
        String objName = firstCall.group(1);

        Pattern objRe = Pattern.compile("(?:var\\s+|let\\s+|const\\s+)?" + Pattern.quote(objName) + "\\s*=\\s*\\{([\\s\\S]*?)\\};");
        Matcher objMatch = objRe.matcher(baseJs);
        if (!objMatch.find()) return operations;
        String objBody = objMatch.group(1);

        Map<String, OpType> methodTypes = new HashMap<>();
        Matcher methodIter = METHOD_DEF_RE.matcher(objBody);
        while (methodIter.find()) {
            String mName = methodIter.group(1);
            String mBody = methodIter.group(2);
            if (mBody.contains("reverse")) {
                methodTypes.put(mName, OpType.REVERSE);
            } else if (mBody.contains("splice") || mBody.contains("slice")) {
                methodTypes.put(mName, OpType.SLICE);
            } else if (mBody.contains("%") || mBody.contains("[0]=") || mBody.contains("[0]") || mBody.contains("c=a[0]")) {
                methodTypes.put(mName, OpType.SWAP);
            }
        }

        Matcher callIter = CALL_RE.matcher(funcBody);
        while (callIter.find()) {
            if (!objName.equals(callIter.group(1))) continue;
            OpType type = methodTypes.get(callIter.group(2));
            if (type == null) continue;
            int arg = callIter.group(3) != null ? parseIntSafe(callIter.group(3), 0) : 0;
            operations.add(new CipherOp(type, arg));
        }
        return operations;
    }

    private static String findCipherFunctionBody(String baseJs) {
        String funcName = null;
        Matcher m1 = SIG_FUNC_RE1.matcher(baseJs);
        if (m1.find()) {
            funcName = m1.group(1);
        } else {
            Matcher m2 = SIG_FUNC_RE2.matcher(baseJs);
            if (m2.find()) funcName = m2.group(1);
        }

        if (funcName != null) {
            Pattern defRe = Pattern.compile("(?:var\\s+|let\\s+|const\\s+)?" + Pattern.quote(funcName) + "\\s*=\\s*function\\s*\\([^)]*\\)\\s*\\{");
            Matcher dm = defRe.matcher(baseJs);
            if (dm.find()) {
                String body = extractBalancedBraces(baseJs, dm.end() - 1);
                if (!body.isEmpty()) return body;
            }
        }

        int splitIdx = baseJs.indexOf(".split(\"\"");
        if (splitIdx == -1) splitIdx = baseJs.indexOf(".split('')");
        while (splitIdx != -1) {
            int joinIdx = baseJs.indexOf(".join(\"\"", splitIdx);
            if (joinIdx == -1) joinIdx = baseJs.indexOf(".join('')", splitIdx);
            if (joinIdx != -1 && (joinIdx - splitIdx) < 600) {
                int braceStart = baseJs.lastIndexOf('{', splitIdx);
                if (braceStart != -1) {
                    String body = extractBalancedBraces(baseJs, braceStart);
                    if (!body.isEmpty()) return body;
                }
            }
            splitIdx = baseJs.indexOf(".split(", splitIdx + 1);
        }
        return "";
    }

    public static String executeCipherOperations(String input, List<CipherOp> ops) {
        char[] chars = input.toCharArray();
        int start = 0;
        int end = chars.length;
        for (CipherOp op : ops) {
            int len = end - start;
            if (len <= 0) break;
            switch (op.type()) {
                case REVERSE -> {
                    for (int l = start, r = end - 1; l < r; l++, r--) {
                        char tmp = chars[l];
                        chars[l] = chars[r];
                        chars[r] = tmp;
                    }
                }
                case SLICE -> {
                    if (op.arg() > 0 && op.arg() < len) {
                        start += op.arg();
                    }
                }
                case SWAP -> {
                    if (op.arg() > 0) {
                        int idx = start + (op.arg() % len);
                        char tmp = chars[start];
                        chars[start] = chars[idx];
                        chars[idx] = tmp;
                    }
                }
            }
        }
        return new String(chars, start, end - start);
    }

    private static String applyNTokenTransform(String streamUrl, String baseJs) {
        if (baseJs == null || baseJs.isEmpty() || !streamUrl.contains("n=")) return streamUrl;
        Matcher nm = Pattern.compile("([?&]n=)([^&]+)").matcher(streamUrl);
        if (!nm.find()) return streamUrl;
        String rawN = urlDecode(nm.group(2));
        String transformed = transformNTokenIfJsAvailable(rawN, baseJs);
        if (transformed.isEmpty() || transformed.equals(rawN)) return streamUrl;
        return streamUrl.substring(0, nm.start(2)) + urlEncode(transformed) + streamUrl.substring(nm.end(2));
    }

    private static String transformNTokenIfJsAvailable(String rawN, String baseJs) {
        try {
            ScriptEngine engine = new ScriptEngineManager().getEngineByName("JavaScript");
            if (engine == null) return rawN;
            String[] patterns = {
                "\\.get\\(\"n\"\\)\\)&&\\([a-zA-Z0-9_$]+=\\s*([a-zA-Z0-9_$]+)\\(",
                "[a-zA-Z0-9_$]+=\\s*([a-zA-Z0-9_$]+)\\([a-zA-Z0-9_$]+\\.get\\(\"n\"\\)\\)"
            };
            String fnName = null;
            for (String p : patterns) {
                Matcher m = Pattern.compile(p).matcher(baseJs);
                if (m.find()) { fnName = m.group(1); break; }
            }
            if (fnName == null) return rawN;
            Matcher dm = Pattern.compile("(?:var\\s+|let\\s+|const\\s+)?" + Pattern.quote(fnName) + "\\s*=\\s*function\\s*\\(([^)]*)\\)\\s*\\{").matcher(baseJs);
            if (!dm.find()) {
                dm = Pattern.compile("function\\s+" + Pattern.quote(fnName) + "\\s*\\(([^)]*)\\)\\s*\\{").matcher(baseJs);
                if (!dm.find()) return rawN;
            }
            String body = extractBalancedBraces(baseJs, dm.end() - 1);
            if (body.isEmpty()) return rawN;
            String param = dm.group(1).trim();
            Object res = engine.eval("(function(" + param + "){" + body + "})('" + rawN.replace("'", "\\'") + "');");
            return res instanceof String s && !s.isEmpty() ? s : rawN;
        } catch (Throwable ignored) {
            return rawN;
        }
    }

    private static String extractCookieValue(String cookies, String name) {
        if (cookies == null || cookies.isBlank()) return "";
        String prefix = name + "=";
        for (String part : cookies.split(";")) {
            String trimmed = part.trim();
            if (trimmed.startsWith(prefix)) {
                return trimmed.substring(prefix.length()).trim();
            }
        }
        return "";
    }

    /** Генерация SAPISIDHASH (+ SAPISID1PHASH / SAPISID3PHASH, как Chrome) для авторизованных запросов с YouTube cookies. */
    public static String generateSapisidHash(String cookies, String origin) {
        if (cookies == null || cookies.isBlank()) return "";
        String sapisid = extractCookieValue(cookies, "SAPISID");
        String p1 = extractCookieValue(cookies, "__Secure-1PAPISID");
        String p3 = extractCookieValue(cookies, "__Secure-3PAPISID");
        String primary = !sapisid.isEmpty() ? sapisid : (!p3.isEmpty() ? p3 : p1);
        if (primary.isEmpty()) return "";

        long ts = Instant.now().getEpochSecond();
        List<String> parts = new ArrayList<>(3);
        parts.add("SAPISIDHASH " + ts + "_" + sha1Hex(ts + " " + primary + " " + origin));
        if (!p1.isEmpty()) {
            parts.add("SAPISID1PHASH " + ts + "_" + sha1Hex(ts + " " + p1 + " " + origin));
        }
        if (!p3.isEmpty()) {
            parts.add("SAPISID3PHASH " + ts + "_" + sha1Hex(ts + " " + p3 + " " + origin));
        }
        return String.join(" ", parts);
    }

    public static String generateWebPoTokenFallback() {
        StringBuilder sb = new StringBuilder(96);
        for (int i = 0; i < 96; i++) {
            sb.append(PO_TOKEN_CHARS.charAt(RANDOM.nextInt(PO_TOKEN_CHARS.length())));
        }
        return sb.toString();
    }

    private static String extractBalancedBraces(String src, int openIdx) {
        int open = 0;
        for (int i = openIdx; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '{') open++;
            else if (c == '}') {
                open--;
                if (open == 0) return src.substring(openIdx + 1, i);
            }
        }
        return "";
    }

    private static String pickBestThumbnail(JsonObject details) {
        JsonObject thumb = getObj(details, "thumbnail");
        if (thumb == null) return "";
        JsonArray arr = getArr(thumb, "thumbnails");
        if (arr == null || arr.isEmpty()) return "";
        String bestUrl = "";
        int bestWidth = 0;
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject t = el.getAsJsonObject();
            int w = getInt(t, "width", 0);
            String u = getStr(t, "url", "");
            if (!u.isEmpty() && w >= bestWidth) {
                bestWidth = w;
                bestUrl = u;
            }
        }
        return bestUrl;
    }

    private static Map<String, String> parseQuery(String qs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String pair : qs.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                map.put(urlDecode(pair.substring(0, eq)), urlDecode(pair.substring(eq + 1)));
            }
        }
        return map;
    }

    private static String sha1Hex(String s) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(40);
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String urlEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return s;
        }
    }

    private static JsonObject getObj(JsonObject obj, String key) {
        return obj != null && obj.has(key) && obj.get(key).isJsonObject() ? obj.getAsJsonObject(key) : null;
    }

    private static JsonArray getArr(JsonObject obj, String key) {
        return obj != null && obj.has(key) && obj.get(key).isJsonArray() ? obj.getAsJsonArray(key) : null;
    }

    private static String getStr(JsonObject obj, String key, String def) {
        return obj != null && obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : def;
    }

    private static int getInt(JsonObject obj, String key, int def) {
        try {
            return obj != null && obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsInt() : def;
        } catch (Exception e) {
            return def;
        }
    }

    private static int parseIntSafe(String s, int def) {
        try { return Integer.parseInt(s); } catch (Exception e) { return def; }
    }
}
