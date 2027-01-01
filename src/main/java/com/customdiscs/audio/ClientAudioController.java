// src/main/java/com/customdiscs/audio/ClientAudioController.java
package com.customdiscs.audio;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.block.RecordPlayerBlock;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.network.DiscNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import com.customdiscs.ui.RadioHud;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class ClientAudioController {
    private record PendingPlay(BlockPos pos, DiscTrackData data, long serverStartTick, long receivedAtMs) {}

    private static final Map<BlockPos, CustomDiscSoundInstance> ACTIVE = new ConcurrentHashMap<>();
    private static final Map<String, PendingPlay> PENDING = new ConcurrentHashMap<>();

    public static void handlePlay(BlockPos pos, DiscTrackData data, long startTick) {
        stop(pos);
        var cached = DiscCacheManager.clientCache().touchAndGet(data.sha256());
        if (cached.isPresent()) {
            startNow(pos, data, cached.get(), startTick);
        } else {
            PENDING.put(data.sha256(), new PendingPlay(pos, data, startTick, System.currentTimeMillis()));
            ClientPlayNetworking.send(new DiscNetworking.RequestAudioC2S(data.sha256()));
        }
    }

    public static void onFileDownloaded(String sha256) {
        com.customdiscs.ui.CoverRenderer.onCacheUpdated(sha256);
        PendingPlay pending = PENDING.remove(sha256);
        if (pending == null) return;
        DiscCacheManager.clientCache().touchAndGet(sha256).ifPresent(path -> {
            long elapsedTicks = (System.currentTimeMillis() - pending.receivedAtMs()) / 50L;
            startNow(pending.pos(), pending.data(), path, pending.serverStartTick() + elapsedTicks);
        });
    }

    private static void startNow(BlockPos pos, DiscTrackData data, Path path, long tickOffset) {
        Minecraft mc = Minecraft.getInstance();
        Vec3 center = RecordPlayerBlock.stationCenter(mc.level, pos);
        boolean station = mc.level != null && mc.level.getBlockState(pos).is(CustomDiscsMod.RECORD_PLAYER_BLOCK);
        CustomDiscSoundInstance instance = station
            ? new CustomDiscSoundInstance(center, path, tickOffset, ClientBoomboxController::volume)
            : new CustomDiscSoundInstance(center, path, tickOffset);
        ACTIVE.put(pos, instance);
        mc.getSoundManager().play(instance);
        RadioHud.start(pos, data, instance, tickOffset);
    }

    public static void stop(BlockPos pos) {
        RadioHud.stop(pos);
        PENDING.values().removeIf(p -> p.pos().equals(pos));
        CustomDiscSoundInstance old = ACTIVE.remove(pos);
        if (old != null) {
            old.markStopped();
            Minecraft.getInstance().getSoundManager().stop(old);
        }
    }

    public static void stopAll() {
        RadioHud.clear();
        PENDING.clear();
        var sm = Minecraft.getInstance().getSoundManager();
        ACTIVE.values().forEach(sound -> {
            sound.markStopped();
            sm.stop(sound);
        });
        ACTIVE.clear();
    }
}
