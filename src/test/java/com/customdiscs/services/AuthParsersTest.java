package com.customdiscs.services;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AuthParsersTest {
    @Test
    void parsesVkHostRedirectUrlAndRawToken() {
        String url = "https://oauth.vk.com/blank.html#access_token=vk1.a.test_token_1234567890&expires_in=86400&user_id=777";
        VkAuthClient.ParsedVkHost parsed = VkAuthClient.parseVkHostInput(url);
        assertNotNull(parsed);
        assertEquals("vk1.a.test_token_1234567890", parsed.accessToken());
        assertEquals("777", parsed.userId());
        assertTrue(parsed.expiresAt() > 0L);

        VkAuthClient.ParsedVkHost raw = VkAuthClient.parseVkHostInput("vk1.a.raw_token_abcdefghijklmnopqrstuvwxyz");
        assertNotNull(raw);
        assertEquals("vk1.a.raw_token_abcdefghijklmnopqrstuvwxyz", raw.accessToken());
        assertEquals(0L, raw.expiresAt());

        assertNull(VkAuthClient.parseVkHostInput("not a token"));
    }

    @Test
    void generatesCompliantVkDeviceIdAndMd5Sig() {
        String deviceId = VkDeviceProfile.generateDeviceId();
        assertTrue(deviceId.matches("^[0-9a-f]{16}:[0-9a-f]{32}$"), "Unexpected device_id: " + deviceId);

        String sig = VkDeviceProfile.calculateSig("audio.getById", List.of(
            Map.entry("audios", "123_456"),
            Map.entry("v", "5.87")
        ), "secret");
        assertEquals(VkDeviceProfile.md5("/method/audio.getById?audios=123_456&v=5.87secret"), sig);
        assertEquals("", VkDeviceProfile.calculateSig("audio.getById", List.of(), ""));
    }

    @Test
    void parsesYandexRedirectUrlAndRawToken() {
        assertEquals(
            "y0_AgAAAAABcdefghij",
            YandexAuthHelper.parseTokenInput("https://music.yandex.ru/#access_token=y0_AgAAAAABcdefghij&token_type=bearer&expires_in=31535645")
        );
        assertEquals("y0_AgAAAAABrawtoken123", YandexAuthHelper.parseTokenInput("y0_AgAAAAABrawtoken123"));
        assertEquals("", YandexAuthHelper.parseTokenInput("https://music.yandex.ru/?error=access_denied"));
    }

    @Test
    void extractsYouTubeVideoIdAndHlsAudioVariant() {
        assertEquals("dQw4w9WgXcQ", YouTubeExtractor.extractVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=RD123"));
        assertEquals("dQw4w9WgXcQ", YouTubeExtractor.extractVideoId("https://youtu.be/dQw4w9WgXcQ?t=10"));
        assertEquals("dQw4w9WgXcQ", YouTubeExtractor.extractVideoId("https://youtube.com/shorts/dQw4w9WgXcQ"));

        String master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="233",NAME="Default",URI="https://example.com/itag/233/index.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="234",NAME="Default",URI="https://example.com/itag/234/index.m3u8"
            """;
        assertEquals("https://example.com/itag/234/index.m3u8", YouTubeExtractor.extractAudioUrlFromMasterManifest(master));
    }

    @Test
    void decryptsYouTubeSignatureCipherViaAst() {
        String fakeBaseJs = """
            var ab={
              rv:function(a){a.reverse()},
              sl:function(a,b){a.splice(0,b)},
              sw:function(a,b){var c=a[0];a[0]=a[b%a.length];a[b%a.length]=c}
            };
            var dec=function(a){a=a.split("");ab.sw(a,2);ab.rv(a);ab.sl(a,1);return a.join("")};
            """;
        // "abcdef" -> swap(0,2) => "cbadef" -> reverse => "fedabc" -> slice(1) => "edabc"
        String url = YouTubeExtractor.decryptSignature("s=abcdef&sp=sig&url=https://example.com/videoplayback?x=1", fakeBaseJs);
        assertEquals("https://example.com/videoplayback?x=1&sig=edabc", url);
    }

    @Test
    void generatesYouTubeSapisidHash() {
        String auth = YouTubeExtractor.generateSapisidHash("SID=1; SAPISID=my_secret_sid; OTHER=2", "https://www.youtube.com");
        assertTrue(auth.matches("^SAPISIDHASH \\d+_[0-9a-f]{40}$"), "Unexpected auth header: " + auth);
        assertEquals("", YouTubeExtractor.generateSapisidHash("SID=only", "https://www.youtube.com"));
    }

    @Test
    void detectsPlaylistUrlsAcrossProviders() {
        assertTrue(TrackProviders.isPlaylistUrl("https://www.youtube.com/playlist?list=PLabcDEF123_-xyz"));
        assertEquals("PLabcDEF123_-xyz", TrackProviders.extractYouTubePlaylistId("https://www.youtube.com/playlist?list=PLabcDEF123_-xyz"));
        assertFalse(TrackProviders.isPlaylistUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=RD123"));

        assertTrue(TrackProviders.isPlaylistUrl("https://soundcloud.com/artist/sets/my-mix"));
        assertFalse(TrackProviders.isPlaylistUrl("https://soundcloud.com/artist/single-track"));

        assertTrue(TrackProviders.isPlaylistUrl("https://music.yandex.ru/users/demo/playlists/1003"));
        assertFalse(TrackProviders.isPlaylistUrl("https://music.yandex.ru/track/123456"));

        assertTrue(TrackProviders.isPlaylistUrl("https://vk.com/music/playlist/-12345_67890_abc123"));
        assertTrue(TrackProviders.isPlaylistUrl("https://vk.ru/music/album/-2000301355_11301355_fdf833eba4002ae47d"));
        assertTrue(TrackProviders.isPlaylistUrl("https://vk.ru/audio?z=audio_playlist123_456"));
        assertFalse(TrackProviders.isPlaylistUrl("https://vk.com/audio12345_67890"));
    }

    @Test
    void normalizesVkLoginAndValidatesCoverHosts() {
        assertEquals("+79991234567", VkAuthClient.normalizeLogin("+7 (999) 123-45-67"));
        assertEquals("89991234567", VkAuthClient.normalizeLogin("8-999-123 45 67"));
        assertEquals("user@example.com", VkAuthClient.normalizeLogin(" user@example.com "));

        assertTrue(com.customdiscs.audio.CoverArt.isAllowedCoverHost("sun9-42.vkuserphoto.ru"));
        assertTrue(com.customdiscs.audio.CoverArt.isAllowedCoverHost("pp.userapi.com"));
        assertTrue(com.customdiscs.audio.CoverArt.isAllowedCoverHost("i.mycdn.me"));
        assertTrue(com.customdiscs.audio.CoverArt.isAllowedCoverHost("i1.sndcdn.com"));
        assertTrue(com.customdiscs.audio.CoverArt.isAllowedCoverHost("i.ytimg.com"));
        assertFalse(com.customdiscs.audio.CoverArt.isAllowedCoverHost("evil.example.com"));
        assertEquals("6287487", VkDeviceProfile.VK_HOST_CLIENT_ID);
        assertEquals("2685278", VkDeviceProfile.KATE_CLIENT_ID);
        assertTrue(VkDeviceProfile.KATE_OAUTH_URL.contains("client_id=2685278"));
        assertTrue(VkDeviceProfile.KATE_OAUTH_URL.contains("offline"));
    }

    @Test
    void selectsPasswordlessVkGrantWhenNeedPasswordIsFalse() {
        // Когда VK возвращает flow_name="need_password_and_validation", но verification_method="codegen"
        // и need_password=false — клиент НЕ должен требовать пароль и НЕ должен слать grant_type=password!
        assertFalse(VkAuthClient.shouldRequirePassword("codegen", false));
        assertFalse(VkAuthClient.shouldRequirePassword("push", false));
        assertFalse(VkAuthClient.shouldRequirePassword("sms", false));
        assertTrue(VkAuthClient.shouldRequirePassword("password", false));
        assertTrue(VkAuthClient.shouldRequirePassword("codegen", true));

        assertEquals("without_password", VkAuthClient.selectGrantType("codegen", true, "typed_password"));
        assertEquals("without_password", VkAuthClient.selectGrantType("push", true, ""));
        assertEquals("phone_confirmation_sid", VkAuthClient.selectGrantType("sms", true, "typed_password"));
        assertEquals("phone_confirmation_sid", VkAuthClient.selectGrantType("callreset", true, ""));
        assertEquals("password", VkAuthClient.selectGrantType("password", false, "typed_password"));

        // Бессрочный токен Kate Mobile (expires_in=0 -> expiresAt == 0)
        VkAuthClient.ParsedVkHost kate = VkAuthClient.parseVkHostInput(
            "https://oauth.vk.com/blank.html#access_token=vk1.a.kate_offline_token_12345&expires_in=0&user_id=42"
        );
        assertNotNull(kate);
        assertEquals(0L, kate.expiresAt());
        assertEquals("42", kate.userId());
    }

    @Test
    void parsesNetscapeYouTubeCookiesFile() {
        long future = java.time.Instant.now().getEpochSecond() + 3600;
        long past = 1000L;
        String netscape = """
            # Netscape HTTP Cookie File
            .example.com\tTRUE\t/\tTRUE\t%d\tIGNORED\t1
            .google.com\tTRUE\t/\tTRUE\t%d\tSAPISID\tgoogle_sid
            .youtube.com\tTRUE\t/\tTRUE\t%d\tSAPISID\tyt_sid
            #HttpOnly_.youtube.com\tTRUE\t/\tTRUE\t%d\tSID\thttp_only_sid
            .youtube.com\tTRUE\t/\tTRUE\t%d\tOLD_COOKIE\texpired
            """.formatted(future, future, future, future, past);

        String header = YouTubeExtractor.parseNetscapeCookies(netscape);
        assertEquals("SAPISID=yt_sid; SID=http_only_sid", header);
        assertEquals(2, YouTubeExtractor.countCookiePairs(header));
        assertTrue(YouTubeExtractor.looksLikeFilePath("C:\\Users\\test\\cookies.txt"));
        assertFalse(YouTubeExtractor.looksLikeFilePath("SAPISID=abc; SID=def"));
        assertFalse(YouTubeExtractor.generateSapisidHash(header, "https://www.youtube.com").isEmpty());
    }
}
