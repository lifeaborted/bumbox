package com.customdiscs.audio;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Выделенные низкоприоритетные пулы потоков для аудио-декодирования, сетевой загрузки
 * и декодирования обложек. Полностью изолированы от Render thread, Util.backgroundExecutor()
 * (сборка чанков Minecraft) и ForkJoinPool.commonPool().
 */
public final class AudioExecutors {
    private static final int AUDIO_PRIORITY = Thread.MIN_PRIORITY + 1;
    private static final AtomicInteger DECODE_IDX = new AtomicInteger(1);
    private static final AtomicInteger IO_IDX = new AtomicInteger(1);

    public static final ExecutorService DECODE_EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "customdiscs-decode-" + DECODE_IDX.getAndIncrement());
        t.setDaemon(true);
        t.setPriority(AUDIO_PRIORITY);
        return t;
    });

    public static final ExecutorService IO_EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "customdiscs-io-" + IO_IDX.getAndIncrement());
        t.setDaemon(true);
        t.setPriority(AUDIO_PRIORITY);
        return t;
    });

    private AudioExecutors() {}

    public static Thread startDecodeThread(String name, Runnable task) {
        Thread t = new Thread(task, name);
        t.setDaemon(true);
        t.setPriority(AUDIO_PRIORITY);
        t.start();
        return t;
    }

    public static Thread startIoThread(String name, Runnable task) {
        Thread t = new Thread(task, name);
        t.setDaemon(true);
        t.setPriority(AUDIO_PRIORITY);
        t.start();
        return t;
    }
}
