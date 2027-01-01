// src/main/java/com/customdiscs/audio/MpegTsAndFmp4Demuxer.java
package com.customdiscs.audio;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

public final class MpegTsAndFmp4Demuxer {

    public static boolean isMpegTs(byte[] data) {
        return data.length >= 376 && (data[0] & 0xFF) == 0x47 && (data[188] & 0xFF) == 0x47;
    }

    public static boolean isMp4(byte[] data) {
        return data.length >= 12
            && data[4] == 'f' && data[5] == 't' && data[6] == 'y' && data[7] == 'p';
    }

    public static boolean isFragmentedMp4(byte[] data) {
        int pos = 0;
        while (pos + 8 <= data.length) {
            long size = readU32(data, pos);
            if (size == 0) break;
            if (size == 1 && pos + 16 <= data.length) size = readU64(data, pos + 8);
            if (size < 8 || pos + size > data.length) break;
            if (isBox(data, pos + 4, "moof")) return true;
            pos += (int) size;
        }
        return false;
    }

    /** Извлекает сырой аудиопоток (MP3 или AAC ADTS) из 188-байтного MPEG-TS */
    public static byte[] demuxMpegTs(byte[] ts) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(ts.length);
        int audioPid = -1;
        int pos = 0;

        while (pos + 188 <= ts.length) {
            if ((ts[pos] & 0xFF) != 0x47) {
                pos++;
                continue;
            }
            boolean pusi = (ts[pos + 1] & 0x40) != 0;
            int pid = ((ts[pos + 1] & 0x1F) << 8) | (ts[pos + 2] & 0xFF);
            int afc = (ts[pos + 3] >> 4) & 0x03;

            int payloadPos = pos + 4;
            if ((afc & 0x02) != 0) {
                if (payloadPos >= pos + 188) { pos += 188; continue; }
                payloadPos += 1 + (ts[payloadPos] & 0xFF);
            }
            int packetEnd = pos + 188;
            if ((afc & 0x01) != 0 && payloadPos < packetEnd && pid != 0x0000 && pid != 0x1FFF) {
                if (pusi && payloadPos + 9 <= packetEnd
                        && ts[payloadPos] == 0 && ts[payloadPos + 1] == 0 && ts[payloadPos + 2] == 1) {
                    int streamId = ts[payloadPos + 3] & 0xFF;
                    if (streamId >= 0xC0 && streamId <= 0xDF) {
                        audioPid = pid;
                        int pesHeaderLen = 9 + (ts[payloadPos + 8] & 0xFF);
                        int dataStart = payloadPos + pesHeaderLen;
                        if (dataStart < packetEnd) {
                            out.write(ts, dataStart, packetEnd - dataStart);
                        }
                    }
                } else if (pid == audioPid) {
                    out.write(ts, payloadPos, packetEnd - payloadPos);
                }
            }
            pos += 188;
        }
        if (out.size() == 0) {
            throw new IOException("В MPEG-TS не найдена аудиодорожка.");
        }
        return out.toByteArray();
    }

    /** Разбирает SoundCloud/YouTube fMP4 (init + moof/mdat) и синтезирует 7-байтные ADTS заголовки */
    public static byte[] demuxFmp4ToAdts(byte[] data) throws IOException {
        int[] aacConfig = new int[3]; // [profile, freqIndex, channelConfig]
        boolean[] hasConfig = new boolean[1];
        boolean[] foundEncrypted = new boolean[1];
        boolean[] foundOpus = new boolean[1];
        int[] trexDefaultSampleSize = new int[1];
        List<Integer> currentSamples = new ArrayList<>();
        ByteArrayOutputStream adtsOut = new ByteArrayOutputStream(data.length);

        int pos = 0;
        while (pos + 8 <= data.length) {
            long size = readU32(data, pos);
            int headerLen = 8;
            if (size == 0) size = data.length - pos;
            else if (size == 1 && pos + 16 <= data.length) {
                size = readU64(data, pos + 8);
                headerLen = 16;
            }
            if (size < headerLen || pos + size > data.length) break;
            int end = pos + (int) size;

            if (isBox(data, pos + 4, "moov")) {
                findEsds(data, pos + headerLen, end, aacConfig, hasConfig, foundEncrypted, foundOpus, trexDefaultSampleSize);
            } else if (isBox(data, pos + 4, "moof")) {
                currentSamples.clear();
                parseMoof(data, pos + headerLen, end, currentSamples, trexDefaultSampleSize[0]);
            } else if (isBox(data, pos + 4, "mdat") && hasConfig[0] && !currentSamples.isEmpty()) {
                int mdatPos = pos + headerLen;
                for (int sampleSize : currentSamples) {
                    if (sampleSize <= 0 || mdatPos + sampleSize > end) break;
                    writeAdtsHeader(adtsOut, aacConfig[0], aacConfig[1], aacConfig[2], sampleSize);
                    adtsOut.write(data, mdatPos, sampleSize);
                    mdatPos += sampleSize;
                }
                currentSamples.clear();
            }
            pos = end;
        }
        if (adtsOut.size() == 0) {
            if (foundEncrypted[0]) {
                throw new IOException("Аудиопоток защищён DRM (encrypted fMP4/enca) и не может быть декодирован.");
            }
            if (foundOpus[0]) {
                throw new IOException("В fMP4 обнаружен кодек Opus (требуется AAC или MP3).");
            }
            throw new IOException("В fMP4 не найдено AAC-аудио.");
        }
        return adtsOut.toByteArray();
    }

    private static void findEsds(byte[] d, int start, int end, int[] cfg, boolean[] found,
                                 boolean[] foundEncrypted, boolean[] foundOpus, int[] trexDefaultSampleSize) {
        int pos = start;
        while (pos + 8 <= end) {
            long size = readU32(d, pos);
            if (size < 8 || pos + size > end) break;
            int boxEnd = pos + (int) size;
            if (isBox(d, pos + 4, "trak") || isBox(d, pos + 4, "mdia")
                    || isBox(d, pos + 4, "minf") || isBox(d, pos + 4, "stbl")
                    || isBox(d, pos + 4, "mvex")) {
                findEsds(d, pos + 8, boxEnd, cfg, found, foundEncrypted, foundOpus, trexDefaultSampleSize);
            } else if (isBox(d, pos + 4, "trex") && pos + 28 <= boxEnd) {
                trexDefaultSampleSize[0] = (int) readU32(d, pos + 24);
            } else if (isBox(d, pos + 4, "stsd") && pos + 16 <= boxEnd) {
                findEsds(d, pos + 16, boxEnd, cfg, found, foundEncrypted, foundOpus, trexDefaultSampleSize);
            } else if (isBox(d, pos + 4, "enca")) {
                foundEncrypted[0] = true;
            } else if (isBox(d, pos + 4, "Opus") || isBox(d, pos + 4, "opus")) {
                foundOpus[0] = true;
            } else if (isBox(d, pos + 4, "mp4a") && !found[0]) {
                int ver = (pos + 18 <= boxEnd) ? (((d[pos + 16] & 0xFF) << 8) | (d[pos + 17] & 0xFF)) : 0;
                int inner = (ver == 1) ? 52 : (ver == 2 ? 72 : 36);
                if (pos + inner < boxEnd) {
                    findEsds(d, pos + inner, boxEnd, cfg, found, foundEncrypted, foundOpus, trexDefaultSampleSize);
                }
            } else if (isBox(d, pos + 4, "esds") && !found[0] && pos + 12 < boxEnd) {
                parseEsds(d, pos + 12, boxEnd, cfg, found);
            }
            pos = boxEnd;
        }
    }

    private static void parseEsds(byte[] d, int pos, int end, int[] cfg, boolean[] found) {
        while (pos + 2 < end) {
            int tag = d[pos++] & 0xFF;
            int len = 0;
            for (int i = 0; i < 4 && pos < end; i++) {
                int b = d[pos++] & 0xFF;
                len = (len << 7) | (b & 0x7F);
                if ((b & 0x80) == 0) break;
            }
            if (tag == 0x03) {
                if (pos + 3 > end) return;
                int flags = d[pos + 2] & 0xFF;
                pos += 3;
                if ((flags & 0x80) != 0) pos += 2;
                if ((flags & 0x40) != 0 && pos < end) pos += 1 + (d[pos] & 0xFF);
                if ((flags & 0x20) != 0) pos += 2;
            } else if (tag == 0x04) {
                pos += 13;
            } else if (tag == 0x05 && pos + 2 <= end) {
                int b0 = d[pos] & 0xFF;
                int b1 = d[pos + 1] & 0xFF;
                int objectType = (b0 >> 3) & 0x1F;
                cfg[0] = Math.max(0, objectType - 1);
                cfg[1] = ((b0 & 0x07) << 1) | ((b1 >> 7) & 0x01);
                cfg[2] = (b1 >> 3) & 0x0F;
                found[0] = true;
                return;
            } else {
                pos += len;
            }
        }
    }

    private static void parseMoof(byte[] d, int start, int end, List<Integer> sampleSizes, int trexDefaultSampleSize) {
        int pos = start;
        int defaultSampleSize = trexDefaultSampleSize;
        while (pos + 8 <= end) {
            long size = readU32(d, pos);
            if (size < 8 || pos + size > end) break;
            int boxEnd = pos + (int) size;
            if (isBox(d, pos + 4, "traf")) {
                parseMoof(d, pos + 8, boxEnd, sampleSizes, defaultSampleSize);
            } else if (isBox(d, pos + 4, "tfhd") && pos + 16 <= boxEnd) {
                int flags = ((d[pos + 9] & 0xFF) << 16) | ((d[pos + 10] & 0xFF) << 8) | (d[pos + 11] & 0xFF);
                int p = pos + 16;
                if ((flags & 0x000001) != 0) p += 8;
                if ((flags & 0x000002) != 0) p += 4;
                if ((flags & 0x000008) != 0) p += 4;
                if ((flags & 0x000010) != 0 && p + 4 <= boxEnd) {
                    defaultSampleSize = (int) readU32(d, p);
                }
            } else if (isBox(d, pos + 4, "trun") && pos + 16 <= boxEnd) {
                int flags = ((d[pos + 9] & 0xFF) << 16) | ((d[pos + 10] & 0xFF) << 8) | (d[pos + 11] & 0xFF);
                int count = (int) readU32(d, pos + 12);
                int p = pos + 16;
                if ((flags & 0x000001) != 0) p += 4;
                if ((flags & 0x000004) != 0) p += 4;
                for (int i = 0; i < count && p <= boxEnd; i++) {
                    if ((flags & 0x000100) != 0) p += 4;
                    int sSize = defaultSampleSize;
                    if ((flags & 0x000200) != 0 && p + 4 <= boxEnd) {
                        sSize = (int) readU32(d, p);
                        p += 4;
                    }
                    if ((flags & 0x000400) != 0) p += 4;
                    if ((flags & 0x000800) != 0) p += 4;
                    sampleSizes.add(sSize);
                }
            }
            pos = boxEnd;
        }
    }

    private static void writeAdtsHeader(ByteArrayOutputStream out, int profile, int freqIdx, int chanCfg, int aacLen) {
        int frameLen = 7 + aacLen;
        out.write(0xFF);
        out.write(0xF1);
        out.write(((profile & 0x03) << 6) | ((freqIdx & 0x0F) << 2) | ((chanCfg >> 2) & 0x01));
        out.write(((chanCfg & 0x03) << 6) | ((frameLen >> 11) & 0x03));
        out.write((frameLen >> 3) & 0xFF);
        out.write(((frameLen & 0x07) << 5) | 0x1F);
        out.write(0xFC);
    }

    private static boolean isBox(byte[] d, int offset, String name) {
        return d[offset] == name.charAt(0) && d[offset + 1] == name.charAt(1)
            && d[offset + 2] == name.charAt(2) && d[offset + 3] == name.charAt(3);
    }

    private static long readU32(byte[] d, int o) {
        return ByteBuffer.wrap(d, o, 4).order(ByteOrder.BIG_ENDIAN).getInt() & 0xFFFFFFFFL;
    }

    private static long readU64(byte[] d, int o) {
        return ByteBuffer.wrap(d, o, 8).order(ByteOrder.BIG_ENDIAN).getLong();
    }
}
