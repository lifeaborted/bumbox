package com.customdiscs.services;

import com.customdiscs.audio.AudioExecutors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Фоновый буферизующий InputStream с автовозобновлением по HTTP Range:
 * - Вычитывает HTTP-поток на полной скорости в чанки по 64 КБ и быстро закрывает сокет
 *   (убирает обрывы по idle/write таймауту CDN, как на Яндекс Музыке);
 * - Отдаёт байты читателю сразу с нулевого байта (мгновенный старт воспроизведения);
 * - При преждевременном EOF или сетевом сбое автоматически докачивает остаток
 *   через Range: bytes=<offset>- (до 3 повторов).
 */
public final class ResumableSpoolInputStream extends InputStream {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private static final int CHUNK_SIZE = 64 * 1024;
    private static final int MAX_RETRIES = 3;
    private static final long RETRY_BACKOFF_MS = 250L;

    public record Response(InputStream body, long contentLength, boolean partialContent, long totalLength) {}

    @FunctionalInterface
    public interface RangeOpener {
        Response open(long rangeStart) throws IOException;
    }

    private final RangeOpener opener;
    private final int maxBytes;
    private final Object lock = new Object();
    private final List<byte[]> chunks = new ArrayList<>();
    private final List<Long> chunkStarts = new ArrayList<>();
    private long flushedTotal;
    private int readChunkIndex;
    private long totalReceived;
    private long expectedTotal = -1L;
    private boolean spoolDone;
    private IOException spoolError;
    private volatile boolean closed;

    private long readPos;
    private final Thread spoolThread;

    public ResumableSpoolInputStream(RangeOpener opener, int maxBytes) throws IOException {
        this.opener = opener;
        this.maxBytes = Math.max(CHUNK_SIZE, maxBytes);
        Response first = opener.open(0L);
        if (first.totalLength() > 0L) {
            this.expectedTotal = first.totalLength();
        } else if (first.contentLength() > 0L) {
            this.expectedTotal = first.contentLength();
        }
        this.spoolThread = AudioExecutors.startIoThread("customdiscs-http-spool", () -> spoolLoop(first));
    }

    private void spoolLoop(Response initial) {
        Response current = initial;
        int retries = 0;
        byte[] buf = new byte[CHUNK_SIZE];
        int partialFill = 0;
        byte[] partialChunk = new byte[CHUNK_SIZE];

        try {
            while (!closed) {
                if (current == null) {
                    if (retries >= MAX_RETRIES) {
                        throw new IOException("Поток оборвался после " + totalReceived + " байт (повторы исчерпаны)");
                    }
                    retries++;
                    LOGGER.debug("ResumableSpool: retry #{} from byte {} (expected={})", retries, totalReceived, expectedTotal);
                    try {
                        Thread.sleep(RETRY_BACKOFF_MS * retries);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (closed) return;
                    try {
                        current = opener.open(totalReceived);
                    } catch (IOException openErr) {
                        if (retries >= MAX_RETRIES) throw openErr;
                        continue;
                    }
                    if (current.totalLength() > 0L) {
                        expectedTotal = current.totalLength();
                    }
                    if (!current.partialContent() && totalReceived > 0L) {
                        // Сервер проигнорировал Range и вернул файл с начала — пропускаем уже полученные байты
                        skipFully(current.body(), totalReceived);
                    }
                }

                InputStream body = current.body();
                try {
                    while (!closed) {
                        int maxRead = Math.min(buf.length, maxBytes - (int) Math.min(maxBytes, totalReceived));
                        if (maxRead <= 0) {
                            // Достигнут лимит размера
                            expectedTotal = totalReceived;
                            break;
                        }
                        int n = body.read(buf, 0, maxRead);
                        if (n == -1) break;
                        if (n == 0) continue;

                        int off = 0;
                        while (off < n) {
                            int take = Math.min(CHUNK_SIZE - partialFill, n - off);
                            System.arraycopy(buf, off, partialChunk, partialFill, take);
                            partialFill += take;
                            off += take;
                            if (partialFill == CHUNK_SIZE) {
                                appendChunk(partialChunk, CHUNK_SIZE);
                                partialChunk = new byte[CHUNK_SIZE];
                                partialFill = 0;
                            }
                        }
                        synchronized (lock) {
                            totalReceived += n;
                            lock.notifyAll();
                        }
                    }
                } catch (IOException readErr) {
                    if (closed) return;
                    if (partialFill > 0) {
                        appendChunk(partialChunk, partialFill);
                        partialChunk = new byte[CHUNK_SIZE];
                        partialFill = 0;
                    }
                    closeQuietly(body);
                    current = null;
                    if (retries >= MAX_RETRIES) throw readErr;
                    continue;
                } finally {
                    closeQuietly(body);
                    current = null;
                }

                if (closed) return;
                if (expectedTotal > 0L && totalReceived < expectedTotal && retries < MAX_RETRIES) {
                    // Преждевременный EOF (характерно для CDN Яндекс Музыки) — докачиваем хвост по Range
                    if (partialFill > 0) {
                        appendChunk(partialChunk, partialFill);
                        partialChunk = new byte[CHUNK_SIZE];
                        partialFill = 0;
                    }
                    continue;
                }
                break;
            }

            if (partialFill > 0 && !closed) {
                appendChunk(partialChunk, partialFill);
            }
            synchronized (lock) {
                spoolDone = true;
                lock.notifyAll();
            }
        } catch (IOException fatal) {
            if (!closed) {
                LOGGER.warn("ResumableSpool: aborted at {} / {} bytes: {}", totalReceived, expectedTotal, fatal.getMessage());
                synchronized (lock) {
                    spoolError = fatal;
                    spoolDone = true;
                    lock.notifyAll();
                }
            }
        } finally {
            if (current != null) closeQuietly(current.body());
        }
    }

    private void appendChunk(byte[] data, int len) {
        byte[] stored;
        if (len == data.length) {
            stored = data;
        } else {
            stored = new byte[len];
            System.arraycopy(data, 0, stored, 0, len);
        }
        synchronized (lock) {
            chunkStarts.add(flushedTotal);
            chunks.add(stored);
            flushedTotal += len;
            lock.notifyAll();
        }
    }

    private void skipFully(InputStream in, long bytes) throws IOException {
        byte[] discard = new byte[16 * 1024];
        long left = bytes;
        while (left > 0L && !closed) {
            int n = in.read(discard, 0, (int) Math.min(discard.length, left));
            if (n == -1) throw new EOFException("Unexpected EOF while skipping to Range offset");
            left -= n;
        }
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try { in.close(); } catch (IOException ignored) {}
        }
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        int n = read(one, 0, 1);
        return n == -1 ? -1 : (one[0] & 0xFF);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        if (len <= 0) return 0;
        synchronized (lock) {
            while (!closed) {
                long available = flushedTotal - readPos;
                if (available > 0L) {
                    int toCopy = (int) Math.min(len, available);
                    int copied = 0;
                    while (copied < toCopy && readChunkIndex < chunks.size()) {
                        byte[] chunk = chunks.get(readChunkIndex);
                        if (chunk == null) {
                            readChunkIndex++;
                            continue;
                        }
                        long start = chunkStarts.get(readChunkIndex);
                        int offsetInChunk = (int) (readPos - start);
                        int remainingInChunk = chunk.length - offsetInChunk;
                        if (remainingInChunk <= 0) {
                            chunks.set(readChunkIndex, null);
                            readChunkIndex++;
                            continue;
                        }
                        int take = Math.min(toCopy - copied, remainingInChunk);
                        System.arraycopy(chunk, offsetInChunk, b, off + copied, take);
                        readPos += take;
                        copied += take;
                        if (offsetInChunk + take >= chunk.length) {
                            chunks.set(readChunkIndex, null);
                            readChunkIndex++;
                        }
                    }
                    return copied > 0 ? copied : -1;
                }
                if (spoolDone) {
                    if (spoolError != null) throw spoolError;
                    return -1;
                }
                try {
                    lock.wait(100L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Чтение буферизованного потока прервано", e);
                }
            }
            return -1;
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            spoolThread.interrupt();
            synchronized (lock) {
                chunks.clear();
                chunkStarts.clear();
                spoolDone = true;
                lock.notifyAll();
            }
        }
    }
}
