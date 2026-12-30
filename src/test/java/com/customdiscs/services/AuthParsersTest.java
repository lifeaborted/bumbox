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

        // SAPISID должен иметь приоритет даже если __Secure-1PAPISID / __Secure-3PAPISID идут раньше,
        // а заголовок должен включать SAPISIDHASH + SAPISID1PHASH + SAPISID3PHASH (как в Chrome).
        String fullAuth = YouTubeExtractor.generateSapisidHash(
            "__Secure-3PAPISID=p3val; __Secure-1PAPISID=p1val; SAPISID=mainval; SID=1",
            "https://music.youtube.com"
        );
        assertTrue(fullAuth.contains("SAPISIDHASH "), "Missing SAPISIDHASH: " + fullAuth);
        assertTrue(fullAuth.contains("SAPISID1PHASH "), "Missing SAPISID1PHASH: " + fullAuth);
        assertTrue(fullAuth.contains("SAPISID3PHASH "), "Missing SAPISID3PHASH: " + fullAuth);
        String[] tokens = fullAuth.split(" ");
        assertEquals(6, tokens.length, "Expected 3 scheme+hash pairs: " + fullAuth);
        assertEquals("", YouTubeExtractor.generateSapisidHash("SID=only", "https://www.youtube.com"));
    }

    @Test
    void youtubeMobileClientsOmitCookiesAndKeepMultiCandidateDescriptor() {
        Map<String, String> iosHeaders = YouTubeExtractor.downloadHeadersFor("IOS", "SAPISID=secret");
        assertEquals(1, iosHeaders.size());
        assertTrue(iosHeaders.get("User-Agent").contains("com.google.ios.youtube/"));
        assertFalse(iosHeaders.containsKey("Cookie"));

        Map<String, String> androidHeaders = YouTubeExtractor.downloadHeadersFor("ANDROID", "SAPISID=secret");
        assertEquals(1, androidHeaders.size());
        assertTrue(androidHeaders.get("User-Agent").contains("com.google.android.youtube/"));
        assertFalse(androidHeaders.containsKey("Cookie"));

        var c1 = new YouTubeExtractor.StreamCandidate("https://a.example/1", false, iosHeaders);
        var c2 = new YouTubeExtractor.StreamCandidate("https://b.example/2", true, androidHeaders);
        var desc = new TrackProviders.StreamDescriptor(
            "youtube", "Artist", "Title", 180, 0xFF3333, "", c1.url(), c1.headers(), c1.hls(), List.of(c1, c2)
        );
        assertEquals(2, desc.candidates().size());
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
        assertEquals("2274003", VkDeviceProfile.CLIENT_ID);
        assertEquals("6287487", VkDeviceProfile.VK_HOST_CLIENT_ID);
    }

    @Test
    void mapsEcosystemOtpMethodsAndParsesWebViewQrPayloadWithCookies() {
        assertEquals("ecosystem.sendOtpPush", VkAuthClient.sendOtpMethodFor("push"));
        assertEquals("ecosystem.sendOtpSms", VkAuthClient.sendOtpMethodFor("sms"));
        assertEquals("ecosystem.sendOtpEmail", VkAuthClient.sendOtpMethodFor("email"));
        assertEquals("ecosystem.sendOtpCallReset", VkAuthClient.sendOtpMethodFor("callreset"));
        assertNull(VkAuthClient.sendOtpMethodFor("codegen"));

        assertEquals("without_password", VkAuthClient.selectGrantType("push", true, ""));
        assertEquals("phone_confirmation_sid", VkAuthClient.selectGrantType("sms", true, "pass"));
        assertEquals("password", VkAuthClient.selectGrantType("codegen", false, "pass"));

        String jsonPayload = """
            {
              "redirect_url": "https://oauth.vk.com/blank.html#access_token=vk1.a.qr_test_token_1234567890&expires_in=86400&user_id=12345",
              "cookies": [
                {"domain": ".vk.com", "path": "/", "name": "remixsid", "value": "sid_abc", "secure": true},
                {"domain": ".login.vk.com", "path": "/", "name": "p", "value": "p_xyz", "secure": true}
              ]
            }
            """;
        VkAuthClient.WebViewVkOutput out = VkAuthClient.parseWebViewVkOutput(jsonPayload);
        assertNotNull(out);
        assertEquals("vk1.a.qr_test_token_1234567890", out.parsed().accessToken());
        assertEquals("12345", out.parsed().userId());
        assertTrue(out.parsed().expiresAt() > 0L);
        assertTrue(out.webCookiesJson().contains("remixsid"));
        assertTrue(out.webCookiesJson().contains("p_xyz"));

        // Промежуточный редирект id.vk / login.vk с query ?/&access_token= НЕ должен перехватываться раньше blank.html#access_token=
        assertFalse(VkAuthClient.isFinalVkOAuthRedirect(
            "https://login.vk.com/?act=connect_authorize&access_token=anon_temp_token&uuid=123"
        ));
        assertTrue(VkAuthClient.isFinalVkOAuthRedirect(
            "https://oauth.vk.com/blank.html#access_token=vk1.a.real_user_token&expires_in=86400&user_id=12345"
        ));

        // Регрессионный тест: UTF-8 BOM (\uFEFF) + экранирование \u0026 из .NET System.Text.Json
        // НЕ должны склеивать хвост JSON с access_token и вызывать invalid access_token (4)!
        String bomEscapedPayload = "\uFEFF{\"redirect_url\":\"https://oauth.vk.com/blank.html#access_token=vk1.a.clean_token_ABC-123_xyz\\u0026expires_in=86400\\u0026user_id=777\",\"cookies\":[{\"domain\":\".vk.com\",\"path\":\"/\",\"name\":\"remixsid\",\"value\":\"sid_val\",\"secure\":true}]}";
        VkAuthClient.WebViewVkOutput bomOut = VkAuthClient.parseWebViewVkOutput(bomEscapedPayload);
        assertNotNull(bomOut);
        assertEquals("vk1.a.clean_token_ABC-123_xyz", bomOut.parsed().accessToken());
        assertEquals("777", bomOut.parsed().userId());
        assertTrue(bomOut.parsed().expiresAt() > 0L);
        assertTrue(bomOut.webCookiesJson().contains("sid_val"));
    }

    @Test
    void parsesYouTubeMusicWebRemixLikedTracks() {
        String webRemixBrowseJson = """
            {
              "contents": {
                "singleColumnBrowseResultsRenderer": {
                  "tabs": [{
                    "tabRenderer": {
                      "content": {
                        "sectionListRenderer": {
                          "contents": [{
                            "musicPlaylistShelfRenderer": {
                              "contents": [{
                                "musicResponsiveListItemRenderer": {
                                  "playlistItemData": { "videoId": "QYh6mYIJG2Y" },
                                  "flexColumns": [
                                    {
                                      "musicResponsiveListItemFlexColumnRenderer": {
                                        "text": { "runs": [{ "text": "7 rings" }] }
                                      }
                                    },
                                    {
                                      "musicResponsiveListItemFlexColumnRenderer": {
                                        "text": {
                                          "runs": [
                                            { "text": "Ariana Grande" },
                                            { "text": " • " },
                                            { "text": "thank u, next" }
                                          ]
                                        }
                                      }
                                    }
                                  ],
                                  "fixedColumns": [
                                    {
                                      "musicResponsiveListItemFixedColumnRenderer": {
                                        "text": { "runs": [{ "text": "2:59" }] }
                                      }
                                    }
                                  ],
                                  "thumbnail": {
                                    "musicThumbnailRenderer": {
                                      "thumbnail": {
                                        "thumbnails": [
                                          { "url": "https://lh3.googleusercontent.com/small", "width": 60 },
                                          { "url": "https://lh3.googleusercontent.com/large", "width": 544 }
                                        ]
                                      }
                                    }
                                  }
                                }
                              }]
                            }
                          }]
                        }
                      }
                    }
                  }]
                }
              }
            }
            """;
        var root = com.google.gson.JsonParser.parseString(webRemixBrowseJson);
        java.util.List<TrackProviders.FavoriteTrack> list = new java.util.ArrayList<>();
        TrackProviders.parseYtMusicBrowseTracks(root, list, new java.util.HashSet<>(), 50);

        assertEquals(1, list.size());
        TrackProviders.FavoriteTrack t = list.get(0);
        assertEquals("youtube", t.source());
        assertEquals("https://www.youtube.com/watch?v=QYh6mYIJG2Y", t.url());
        assertEquals("7 rings", t.title());
        assertEquals("Ariana Grande", t.artist());
        assertEquals(179, t.durationSec());
        assertEquals("https://lh3.googleusercontent.com/large", t.artwork());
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
