package com.customdiscs.audio;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscTrackData;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public final class BukkitRadioClient {
    private static final Logger LOGGER = LoggerFactory.getLogger("customdiscs");
    private static final ResourceLocation CAPABILITY = CustomDiscsMod.id("bukkit_radio_v1");
    private static BoomboxSoundInstance sound;
    private static int generation;
    private static int startupTicks;

    private BukkitRadioClient() {}

    public static void register() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
            literal("customdiscsradio")
                .requires(source -> source.getPlayer().hasPermissions(1))
                .then(literal("play").then(argument("file", StringArgumentType.greedyString()).executes(ctx ->
                    play(StringArgumentType.getString(ctx, "file")))))
                .then(literal("stop").executes(ctx -> {
                    stop();
                    return 1;
                }))
        ));
    }

    private static int play(String file) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || !ClientPlayNetworking.canSend(CAPABILITY)) {
            feedback("Сервер не поддерживает Custom Discs Radio.");
            return 0;
        }
        stop();
        int request = generation;
        var connection = mc.getConnection();
        var level = mc.level;
        Thread.ofVirtual().start(() -> {
            try {
                Path path = Path.of(file.strip());
                if (!Files.isRegularFile(path)) throw new IllegalArgumentException("Файл не найден");
                PureJavaAudioDecoder.DecodedPcm decoded;
                try (var input = Files.newInputStream(path)) {
                    decoded = PureJavaAudioDecoder.decodeNativeMonoPcm(input, DiscTrackData.MAX_DURATION_SEC);
                }
                mc.execute(() -> {
                    if (request != generation || mc.getConnection() != connection || mc.level != level
                        || mc.player == null || !ClientPlayNetworking.canSend(CAPABILITY)) return;
                    start(mc, decoded);
                });
            } catch (Exception | LinkageError ex) {
                LOGGER.error("BukkitRadioClient: failed to open audio file {}", file, ex);
                mc.execute(() -> {
                    if (request == generation) {
                        String msg = ex instanceof LinkageError
                            ? ("Ошибка декодера: " + ex.getClass().getSimpleName())
                            : "Не удалось открыть аудиофайл. Проверь путь и формат MP3, AAC или M4A.";
                        feedback(msg);
                    }
                });
            }
        });
        return 1;
    }

    private static void start(Minecraft mc, PureJavaAudioDecoder.DecodedPcm decoded) {
        if (decoded.sampleRate() < 8000 || decoded.sampleRate() > 96000) {
            feedback("Частота аудио должна быть от 8 до 96 кГц.");
            return;
        }
        var player = mc.player;
        var data = new DiscTrackData("", "", "local", "", "Custom Discs Radio",
            decoded.monoPcm().length / decoded.sampleRate(), CoverArt.DEFAULT_LABEL_COLOR);
        float volume = ClientBoomboxController.volume();
        var transmitter = LiveAudioClientManager.beginBoomboxTransmit(
            data, false, player.getX(), player.getY(), player.getZ(), volume);
        sound = new BoomboxSoundInstance(() -> new AdpcmAudioStream(decoded), ClientBoomboxController::equalizer, transmitter);
        sound.setBoomboxVolume(volume);
        startupTicks = 100;
        mc.getSoundManager().play(sound);
        feedback("Трансляция включена. Команда /customdiscsradio stop остановит её.");
    }

    public static void tick(Minecraft mc) {
        if (sound == null) return;
        if (mc.player == null || !ClientPlayNetworking.canSend(CAPABILITY)
            || (startupTicks-- <= 0 && !mc.getSoundManager().isActive(sound))) {
            stop();
        } else {
            LiveAudioClientManager.updateActiveTransmit(false, mc.player.getX(), mc.player.getY(), mc.player.getZ(),
                ClientBoomboxController.volume(), false);
        }
    }

    public static void stop() {
        generation++;
        if (sound == null) return;
        sound.markStopped();
        Minecraft.getInstance().getSoundManager().stop(sound);
        sound = null;
        LiveAudioClientManager.stopTransmit();
    }

    private static void feedback(String message) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(Component.literal(message), false);
    }
}
