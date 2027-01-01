package com.customdiscs.audio;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Лёгкий zero-allocation таймер диагностики фризов: логирует в latest.log только
 * реальные спайки (превышение порога в миллисекундах) с rate-limit 2 сек на категорию,
 * чтобы можно было точно сопоставить фриз кадра с подкачкой чанка/декодированием/рендером.
 */
public final class PerfMonitor {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs-perf");
    private static final long MIN_INTERVAL_NS = 2_000_000_000L;
    private static final Map<String, Long> LAST_LOG_NS = new ConcurrentHashMap<>();

    private PerfMonitor() {}

    public static long start() {
        return System.nanoTime();
    }

    public static void check(String category, long startNs, double warnThresholdMs, String detail) {
        long now = System.nanoTime();
        double elapsedMs = (now - startNs) / 1_000_000.0;
        if (elapsedMs < warnThresholdMs) return;
        Long prev = LAST_LOG_NS.get(category);
        if (prev != null && (now - prev) < MIN_INTERVAL_NS) return;
        LAST_LOG_NS.put(category, now);
        if (detail == null || detail.isEmpty()) {
            LOGGER.warn("[Perf] {} заняло {} мс (порог {} мс) [thread={}]",
                category, formatMs(elapsedMs), formatMs(warnThresholdMs), Thread.currentThread().getName());
        } else {
            LOGGER.warn("[Perf] {} заняло {} мс (порог {} мс): {} [thread={}]",
                category, formatMs(elapsedMs), formatMs(warnThresholdMs), detail, Thread.currentThread().getName());
        }
    }

    public static void note(String category, String message) {
        long now = System.nanoTime();
        Long prev = LAST_LOG_NS.get(category);
        if (prev != null && (now - prev) < MIN_INTERVAL_NS) return;
        LAST_LOG_NS.put(category, now);
        LOGGER.warn("[Perf] {}: {} [thread={}]", category, message, Thread.currentThread().getName());
    }

    private static String formatMs(double ms) {
        long tenths = Math.round(ms * 10.0);
        return (tenths / 10) + "." + Math.abs(tenths % 10);
    }
}
