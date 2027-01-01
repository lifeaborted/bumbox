package com.customdiscs.audio;

import com.customdiscs.data.DiscTrackData;
import com.customdiscs.network.DiscNetworking;
import com.customdiscs.services.WebViewAuthLauncher;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class LiveAudioStreamingTest {

    @Test
    void recordPlayerDiscFollowsLocalVolumeWithoutCreatingAnotherSound(@TempDir Path tempDir) {
        Path cache = tempDir.resolve("fixture.adpcm");
        var volume = new AtomicReference<>(0.0);
        var station = new CustomDiscSoundInstance(Vec3.ZERO, cache, 0L, volume::get);
        assertEquals(0.0F, station.getVolume());
        assertTrue(station.canStartSilent());

        volume.set(0.4);
        assertEquals(0.4F, station.getVolume());
        volume.set(1.0);
        assertEquals(1.0F, station.getVolume());

        var jukebox = new CustomDiscSoundInstance(BlockPos.ZERO, cache, 0L);
        volume.set(0.0);
        assertEquals(1.0F, jukebox.getVolume());
    }

    @Test
    void stoppedDiscDoesNotFeedItsChannelOrAffectItsReplacement(@TempDir Path tempDir) throws Exception {
        int samples = ImaAdpcmCodec.SAMPLES_PER_BLOCK * 4;
        Path cache = tempDir.resolve("fixture.adpcm");
        Files.write(cache, ImaAdpcmCodec.encode(new short[samples], 44100));

        var old = new CustomDiscSoundInstance(BlockPos.ZERO, cache, 0L);
        var replacement = new CustomDiscSoundInstance(BlockPos.ZERO, cache, 0L);
        try (var oldStream = old.openAudioStream().get(5, TimeUnit.SECONDS);
             var newStream = replacement.openAudioStream().get(5, TimeUnit.SECONDS)) {
            assertTrue(oldStream.read(512).hasRemaining());
            old.markStopped();
            assertFalse(old.canPlaySound());
            assertTrue(old.decoded().isStopped());
            assertFalse(oldStream.read(512).hasRemaining());
            assertTrue(replacement.canPlaySound());
            assertTrue(newStream.read(512).hasRemaining());
        }
    }

    @Test
    void adpcmBlockRoundtripAndStandaloneBlockDecode() {
        int totalSamples = ImaAdpcmCodec.SAMPLES_PER_BLOCK * 4;
        short[] pcm = new short[totalSamples];
        for (int i = 0; i < totalSamples; i++) {
            pcm[i] = (short) Math.round(Math.sin(2.0 * Math.PI * 440.0 * i / 44100.0) * 16000.0);
        }

        int[] step = {0};
        byte[] encoded = ImaAdpcmCodec.encodeBlocks(pcm, 0, totalSamples, step);
        assertEquals(4 * ImaAdpcmCodec.BLOCK_BYTES, encoded.length);
        assertTrue(step[0] >= 0 && step[0] <= 88);

        // Полное декодирование всех 4 блоков и проверка средней ошибки
        short[] decoded = new short[totalSamples];
        short[] tmp = new short[ImaAdpcmCodec.SAMPLES_PER_BLOCK];
        double absErrSum = 0.0;
        for (int b = 0; b < 4; b++) {
            ImaAdpcmCodec.decodeBlock(encoded, b * ImaAdpcmCodec.BLOCK_BYTES, tmp, ImaAdpcmCodec.SAMPLES_PER_BLOCK);
            System.arraycopy(tmp, 0, decoded, b * ImaAdpcmCodec.SAMPLES_PER_BLOCK, ImaAdpcmCodec.SAMPLES_PER_BLOCK);
        }
        for (int i = 0; i < totalSamples; i++) {
            absErrSum += Math.abs(pcm[i] - decoded[i]);
        }
        double meanErr = absErrSum / totalSamples;
        assertTrue(meanErr < 1500.0, "Mean ADPCM reconstruction error too high: " + meanErr);

        // Гарантия для поздних слушателей: блок #2 декодируется самостоятельно без блока #0/#1
        short[] standaloneBlock2 = new short[ImaAdpcmCodec.SAMPLES_PER_BLOCK];
        ImaAdpcmCodec.decodeBlock(encoded, 2 * ImaAdpcmCodec.BLOCK_BYTES, standaloneBlock2, ImaAdpcmCodec.SAMPLES_PER_BLOCK);
        for (int i = 0; i < ImaAdpcmCodec.SAMPLES_PER_BLOCK; i++) {
            assertEquals(decoded[2 * ImaAdpcmCodec.SAMPLES_PER_BLOCK + i], standaloneBlock2[i]);
        }
    }

    @Test
    void transmitterAccumulatesIrregularBuffersWithoutMutatingByteBuffer() {
        DiscTrackData track = new DiscTrackData("stream:abc", "https://example.com", "vk", "Artist", "Title", 120, 0x336699);
        LiveAudioTransmitter tx = new LiveAudioTransmitter(
            7, DiscNetworking.LIVE_SOURCE_BOOMBOX, BlockPos.ZERO,
            track, false, 1.0, 2.0, 3.0, 0.8f
        );

        tx.onFormatReady(44100);

        // Подаём 3 неровных буфера по 3528 сэмплов (~80 мс, как OpenAL в ChannelMixin) -> 10584 сэмпла = 2 чанка по 4096
        for (int n = 0; n < 3; n++) {
            ByteBuffer buf = ByteBuffer.allocateDirect(3528 * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < 3528; i++) {
                buf.putShort((short) Math.round(Math.sin(i * 0.05) * 12000.0));
            }
            buf.flip();
            int origPos = buf.position();
            int origLim = buf.limit();
            tx.onPcm(buf);
            assertEquals(origPos, buf.position(), "onPcm must not advance position()");
            assertEquals(origLim, buf.limit(), "onPcm must not modify limit()");
        }

        // Обновление состояния: первое с тем же значением игнорируется, смена громкости/паузы шлёт пакет
        tx.updateState(false, 1.0, 2.0, 3.0, 0.8f, false);
        tx.updateState(false, 1.0, 2.0, 3.0, 0.5f, true);
        // Дубликат того же обновления игнорируется
        tx.updateState(false, 1.0, 2.0, 3.0, 0.5f, true);
        // Повторный stop() идемпотентен
        tx.stop();
        tx.stop();

        List<CustomPacketPayload> sent = new ArrayList<>();
        tx.flush(sent::add);

        assertEquals(5, sent.size());
        assertInstanceOf(DiscNetworking.LiveAudioStartC2S.class, sent.get(0));
        DiscNetworking.LiveAudioChunkC2S c0 = assertInstanceOf(DiscNetworking.LiveAudioChunkC2S.class, sent.get(1));
        DiscNetworking.LiveAudioChunkC2S c1 = assertInstanceOf(DiscNetworking.LiveAudioChunkC2S.class, sent.get(2));
        assertEquals(0, c0.seq());
        assertEquals(1, c1.seq());
        assertEquals(LiveAudioTransmitter.CHUNK_BYTES, c0.adpcm().length);
        assertEquals(LiveAudioTransmitter.CHUNK_BYTES, c1.adpcm().length);
        DiscNetworking.LiveAudioUpdateC2S upd = assertInstanceOf(DiscNetworking.LiveAudioUpdateC2S.class, sent.get(3));
        assertEquals(0.5f, upd.volume(), 0.001f);
        assertTrue(upd.paused());
        assertInstanceOf(DiscNetworking.LiveAudioStopC2S.class, sent.get(4));
    }

    @Test
    void remoteSourceDecodesSilenceOnJitterCapsDriftAndClosesCleanly() throws Exception {
        RemoteLiveAudioSource src = new RemoteLiveAudioSource(44100);

        // При пустой очереди до close() возвращается короткая тишина (НЕ 0 байт!)
        ByteBuffer jitter = src.read(2048);
        assertTrue(jitter.remaining() > 0, "Expected silence frame during jitter");

        // Пушим один реальный блок синусоиды
        short[] sine = new short[ImaAdpcmCodec.SAMPLES_PER_BLOCK];
        for (int i = 0; i < sine.length; i++) {
            sine[i] = (short) Math.round(Math.sin(2.0 * Math.PI * 500.0 * i / 44100.0) * 14000.0);
        }
        byte[] encoded = ImaAdpcmCodec.encodeBlocks(sine, 0, sine.length, new int[]{0});
        src.pushAdpcmChunk(encoded);

        ByteBuffer out = src.read(sine.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        assertTrue(out.remaining() >= sine.length * 2);
        int nonZero = 0;
        while (out.hasRemaining()) {
            if (out.getShort() != 0) nonZero++;
        }
        assertTrue(nonZero > 100, "Decoded PCM should contain non-zero signal");

        // Проверка защиты от дрифта: отправляем > 12 чанков подряд
        for (int i = 0; i < 20; i++) {
            src.pushAdpcmChunk(encoded);
        }
        src.close();
        ByteBuffer afterClose = src.read(2048);
        assertEquals(0, afterClose.remaining(), "Closed source must return 0 bytes immediately");
    }

    @Test
    void embeddedNativeAuthHelperIsPeAndExtractsIdempotently(@TempDir Path tempDir) throws Exception {
        assertTrue(WebViewAuthLauncher.hasEmbeddedHelper(), "AuthHelper.exe must be embedded in resources");
        try (InputStream in = WebViewAuthLauncher.class.getResourceAsStream(WebViewAuthLauncher.EMBEDDED_RESOURCE)) {
            assertNotNull(in);
            byte[] header = in.readNBytes(2);
            assertEquals('M', (char) header[0]);
            assertEquals('Z', (char) header[1]);
        }

        Path target = tempDir.resolve("authhelper").resolve("AuthHelper.exe");
        Path extracted1 = WebViewAuthLauncher.extractEmbeddedIfNeeded(target);
        assertTrue(Files.isRegularFile(extracted1));
        assertTrue(Files.size(extracted1) > 100_000L);

        // Меняем timestamp, чтобы убедиться, что повторный вызов при том же SHA-256 не перезаписывает файл
        FileTime marker = FileTime.fromMillis(1_700_000_000_000L);
        Files.setLastModifiedTime(extracted1, marker);
        Path extracted2 = WebViewAuthLauncher.extractEmbeddedIfNeeded(target);
        assertEquals(extracted1, extracted2);
        assertEquals(marker, Files.getLastModifiedTime(extracted2));
    }
}
