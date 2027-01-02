package com.customdiscs.audio;

import com.customdiscs.data.DiscTrackData;
import com.customdiscs.data.TokenStore;
import com.customdiscs.services.TrackProviders;
import com.customdiscs.ui.RecordPlayerCoverTextures;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Быстрый движок онлайн-стриминга и предзагрузки (по архитектуре VKAudioPlayer):
 * - Кэширует StreamDescriptor (прямые URL/метаданные) на 8 минут;
 * - Запускает StreamingAudioStream сразу по первым кадрам (~0.4–1.0 с вместо 10+ с);
 * - Загружает обложку асинхронно без блокировки старта звука;
 * - Заранее предбуферизирует следующий трек (URL + первые ~5 с декодированного PCM + обложку),
 *   благодаря чему переключение трека (Next / автопереход) происходит мгновенно.
 */
public final class OnlineStreamEngine {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private static final long DESCRIPTOR_TTL_MS = 8 * 60_000L;
    private static final long PREFETCH_TTL_MS = 4 * 60_000L;

    public record ReadyTrack(DiscTrackData data, StreamingAudioStream stream) {}

    private record CachedDescriptor(TrackProviders.StreamDescriptor descriptor, long fetchedAtMs) {
        boolean isFresh() {
            return (System.currentTimeMillis() - fetchedAtMs) < DESCRIPTOR_TTL_MS;
        }
    }

    private record PrefetchedSlot(String url, DiscTrackData data, StreamingAudioStream stream,
                                  long createdAtMs) {
        boolean isFresh() {
            return (System.currentTimeMillis() - createdAtMs) < PREFETCH_TTL_MS;
        }
    }

    private static final Map<String, CachedDescriptor> DESCRIPTOR_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, byte[]> COVER_RGB_CACHE = new ConcurrentHashMap<>();
    private static final AtomicLong PLAYBACK_GEN = new AtomicLong(0);
    private static final AtomicLong PREFETCH_GEN = new AtomicLong(0);
    private static final Object PREFETCH_LOCK = new Object();
    private static PrefetchedSlot prefetched;

    private OnlineStreamEngine() {}

    /** Стабильный ключ онлайн-трека для кэша обложек без записи на диск. */
    public static String streamKey(String url) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(("stream:" + url).getBytes(StandardCharsets.UTF_8));
            return "stream:" + HexFormat.of().formatHex(digest).substring(0, 32);
        } catch (Exception e) {
            return "stream:" + Integer.toHexString(url.hashCode());
        }
    }

    /** Отменяет текущие загрузки/предзагрузки и освобождает предбуфер. */
    public static void cancelAll() {
        PLAYBACK_GEN.incrementAndGet();
        PREFETCH_GEN.incrementAndGet();
        clearPrefetch();
    }

    private static void clearPrefetch() {
        PrefetchedSlot old;
        synchronized (PREFETCH_LOCK) {
            old = prefetched;
            prefetched = null;
        }
        if (old != null) {
            try { old.stream().close(); } catch (IOException ignored) {}
        }
    }

    private static PrefetchedSlot claimPrefetch(String url) {
        synchronized (PREFETCH_LOCK) {
            if (prefetched != null && prefetched.url().equals(url) && prefetched.isFresh()) {
                PrefetchedSlot hit = prefetched;
                prefetched = null;
                return hit;
            }
        }
        return null;
    }

    /**
     * Мгновенно запускает воспроизведение выбранного онлайн-трека и ставит в фон
     * предзагрузку nextTrack (если задан). Предыдущий невыполненный запрос
     * автоматически отменяется через generation counter.
     */
    public static void playAsync(
        TrackProviders.FavoriteTrack track,
        TrackProviders.FavoriteTrack nextTrack,
        Consumer<ReadyTrack> onReadyOnMainThread,
        Consumer<String> onErrorOnMainThread
    ) {
        if (track == null || track.url() == null || track.url().isBlank()) return;
        long gen = PLAYBACK_GEN.incrementAndGet();

        // 1. Проверяем тёплый предбуфер (мгновенный старт!)
        PrefetchedSlot hit = claimPrefetch(track.url());
        if (hit != null) {
            LOGGER.debug("OnlineStreamEngine: instant prefetch hit for {}", track.title());
            ensureCoverAsync(hit.data().sha256(), track.artwork(), hit.stream());
            Minecraft.getInstance().execute(() -> {
                if (PLAYBACK_GEN.get() != gen) {
                    try { hit.stream().close(); } catch (IOException ignored) {}
                    return;
                }
                onReadyOnMainThread.accept(new ReadyTrack(hit.data(), hit.stream()));
            });
            if (nextTrack != null) prefetchAsync(nextTrack);
            return;
        }

        // 2. Иначе открываем прогрессивный поток на выделенном низкоприоритетном пуле (не мешая Render/chunk-потокам)
        AudioExecutors.IO_EXECUTOR.submit(() -> {
            StreamingAudioStream opened = null;
            try {
                if (PLAYBACK_GEN.get() != gen) return;
                ReadyTrack ready = openTrackStreaming(track, gen);
                if (ready == null || PLAYBACK_GEN.get() != gen) {
                    if (ready != null) ready.stream().close();
                    return;
                }
                opened = ready.stream();
                final StreamingAudioStream handoff = opened;
                opened = null;
                Minecraft.getInstance().execute(() -> {
                    if (PLAYBACK_GEN.get() != gen) {
                        try { handoff.close(); } catch (IOException ignored) {}
                        return;
                    }
                    onReadyOnMainThread.accept(ready);
                });
                if (nextTrack != null && PLAYBACK_GEN.get() == gen) {
                    prefetchAsync(nextTrack);
                }
            } catch (Throwable ex) {
                if (ex instanceof VirtualMachineError vme && !(ex instanceof StackOverflowError)) {
                    throw vme;
                }
                if (opened != null) {
                    try { opened.close(); } catch (IOException ignored) {}
                }
                if (ex instanceof LinkageError) {
                    LOGGER.error("OnlineStreamEngine: linkage error while streaming {}", track.url(), ex);
                } else if (PLAYBACK_GEN.get() == gen) {
                    LOGGER.error("OnlineStreamEngine: failed to stream {}", track.url(), ex);
                }
                if (PLAYBACK_GEN.get() != gen) return;
                String msg;
                if (ex instanceof LinkageError) {
                    msg = ex.getClass().getSimpleName()
                        + (ex.getMessage() != null && !ex.getMessage().isBlank() ? ": " + ex.getMessage() : "");
                } else {
                    msg = ex.getMessage() != null && !ex.getMessage().isBlank()
                        ? ex.getMessage() : ex.getClass().getSimpleName();
                }
                Minecraft.getInstance().execute(() -> {
                    if (PLAYBACK_GEN.get() == gen) onErrorOnMainThread.accept(msg);
                });
            }
        });
    }

    /** Фоновая предзагрузка следующего трека (URL + первые ~5 с PCM + обложка). */
    public static void prefetchAsync(TrackProviders.FavoriteTrack nextTrack) {
        if (nextTrack == null || nextTrack.url() == null || nextTrack.url().isBlank()) return;
        synchronized (PREFETCH_LOCK) {
            if (prefetched != null && prefetched.url().equals(nextTrack.url()) && prefetched.isFresh()) {
                return;
            }
        }
        long pGen = PREFETCH_GEN.incrementAndGet();
        clearPrefetch();

        AudioExecutors.IO_EXECUTOR.submit(() -> {
            try {
                // Пауза, чтобы префетч не конкурировал со стартом текущего трека и рендером
                Thread.sleep(2500L);
                if (PREFETCH_GEN.get() != pGen) return;

                TrackProviders.StreamDescriptor desc = resolveCachedDescriptor(nextTrack.url());
                if (PREFETCH_GEN.get() != pGen) return;

                InputStream raw = TrackProviders.openStreamingAudio(desc);
                if (PREFETCH_GEN.get() != pGen) {
                    try { raw.close(); } catch (IOException ignored) {}
                    return;
                }

                StreamingAudioStream stream = new StreamingAudioStream(raw);
                String key = streamKey(nextTrack.url());
                String artUrl = !desc.artwork().isBlank() ? desc.artwork() : nextTrack.artwork();
                ensureCoverAsync(key, artUrl, stream);

                int duration = desc.durationSec() > 0 ? desc.durationSec() : Math.max(1, nextTrack.durationSec());
                DiscTrackData data = new DiscTrackData(
                    key, nextTrack.url(), desc.source(),
                    !desc.artist().isBlank() ? desc.artist() : nextTrack.artist(),
                    !desc.title().isBlank() ? desc.title() : nextTrack.title(),
                    duration, desc.labelColor()
                );

                PrefetchedSlot slot = new PrefetchedSlot(nextTrack.url(), data, stream, System.currentTimeMillis());
                synchronized (PREFETCH_LOCK) {
                    if (PREFETCH_GEN.get() != pGen) {
                        try { stream.close(); } catch (IOException ignored) {}
                        return;
                    }
                    if (prefetched != null) {
                        try { prefetched.stream().close(); } catch (IOException ignored) {}
                    }
                    prefetched = slot;
                }
                LOGGER.debug("OnlineStreamEngine: prefetched next track {}", data.displayName());
            } catch (Throwable ex) {
                if (ex instanceof VirtualMachineError vme && !(ex instanceof StackOverflowError)) {
                    throw vme;
                }
                if (ex instanceof LinkageError) {
                    LOGGER.warn("OnlineStreamEngine: prefetch linkage error for {}", nextTrack.title(), ex);
                } else {
                    LOGGER.debug("OnlineStreamEngine: prefetch skipped for {}: {}", nextTrack.title(), ex.getMessage());
                }
            }
        });
    }

    private static ReadyTrack openTrackStreaming(TrackProviders.FavoriteTrack track, long expectedGen) throws Exception {
        TrackProviders.StreamDescriptor desc = resolveCachedDescriptor(track.url());
        if (PLAYBACK_GEN.get() != expectedGen) return null;

        InputStream raw;
        try {
            raw = TrackProviders.openStreamingAudio(desc);
        } catch (Exception firstErr) {
            // Если закэшированный подписанный URL протух — сбрасываем кэш и пробуем свежий резолв
            DESCRIPTOR_CACHE.remove(track.url());
            desc = resolveCachedDescriptor(track.url());
            if (PLAYBACK_GEN.get() != expectedGen) return null;
            raw = TrackProviders.openStreamingAudio(desc);
        }

        if (PLAYBACK_GEN.get() != expectedGen) {
            try { raw.close(); } catch (IOException ignored) {}
            return null;
        }

        StreamingAudioStream stream = new StreamingAudioStream(raw);
        String key = streamKey(track.url());
        String artUrl = !desc.artwork().isBlank() ? desc.artwork() : track.artwork();
        ensureCoverAsync(key, artUrl, stream);

        int duration = desc.durationSec() > 0 ? desc.durationSec() : Math.max(1, track.durationSec());
        DiscTrackData data = new DiscTrackData(
            key, track.url(), desc.source(),
            !desc.artist().isBlank() ? desc.artist() : track.artist(),
            !desc.title().isBlank() ? desc.title() : track.title(),
            duration, desc.labelColor()
        );
        return new ReadyTrack(data, stream);
    }

    private static TrackProviders.StreamDescriptor resolveCachedDescriptor(String url) throws Exception {
        CachedDescriptor cached = DESCRIPTOR_CACHE.get(url);
        if (cached != null && cached.isFresh()) {
            return cached.descriptor();
        }
        TrackProviders.StreamDescriptor fresh = TrackProviders.resolveStreamDescriptor(url, TokenStore.load());
        if (DESCRIPTOR_CACHE.size() > 128) DESCRIPTOR_CACHE.clear();
        DESCRIPTOR_CACHE.put(url, new CachedDescriptor(fresh, System.currentTimeMillis()));
        return fresh;
    }

    private static void ensureCoverAsync(String key, String artworkUrl, StreamingAudioStream stream) {
        byte[] cachedRgb = COVER_RGB_CACHE.get(key);
        if (cachedRgb != null) {
            stream.setCoverRgb(cachedRgb);
            return;
        }
        if (artworkUrl == null || artworkUrl.isBlank()) return;
        AudioExecutors.IO_EXECUTOR.submit(() -> {
            try {
                BufferedImage sq = CoverArt.fetchSquareImage(artworkUrl);
                if (sq == null) return;
                byte[] rgb64 = CoverArt.toHudRgb64(sq);
                if (rgb64 != null) {
                    if (COVER_RGB_CACHE.size() > 64) COVER_RGB_CACHE.clear();
                    COVER_RGB_CACHE.put(key, rgb64);
                    stream.setCoverRgb(rgb64);
                }
                RecordPlayerCoverTextures.registerMemoryCover(key, sq);
            } catch (Throwable ex) {
                if (ex instanceof VirtualMachineError vme && !(ex instanceof StackOverflowError)) {
                    throw vme;
                }
                LOGGER.debug("OnlineStreamEngine: cover fetch failed for {}: {}", artworkUrl, ex.toString());
            }
        });
    }
}
