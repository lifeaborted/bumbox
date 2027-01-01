// src/main/java/com/customdiscs/CustomDiscsClient.java
package com.customdiscs;

import com.customdiscs.audio.ClientAudioController;
import com.customdiscs.audio.BukkitRadioClient;
import com.customdiscs.audio.BukkitRecordingClient;
import com.customdiscs.audio.ClientBoomboxController;
import com.customdiscs.audio.CoverArt;
import com.customdiscs.audio.LiveAudioClientManager;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.network.DiscNetworking;
import com.customdiscs.ui.DiscRecorderScreen;
import com.customdiscs.ui.BoomboxScreen;
import com.customdiscs.ui.BoomboxRenderer;
import com.customdiscs.ui.BukkitWorldModels;
import com.customdiscs.ui.RecordPlayerCoverTextures;
import com.customdiscs.ui.RecordPlayerRenderer;
import com.customdiscs.ui.RecordPlayerScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.BlockEntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.ColorProviderRegistry;
import net.minecraft.client.gui.screens.MenuScreens;

public class CustomDiscsClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        com.customdiscs.item.BukkitCreativeItems.register();
        BukkitRadioClient.register();
        BukkitRecordingClient.register();
        BukkitWorldModels.register();
        com.customdiscs.audio.BukkitBoomboxSource.register();
        com.customdiscs.audio.BukkitStationState.register();
        com.customdiscs.ui.BukkitDeviceUi.register();
        net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback.EVENT.register(com.customdiscs.ui.RadioHud::render);
        net.fabricmc.fabric.api.client.rendering.v1.BuiltinItemRendererRegistry.INSTANCE.register(
            CustomDiscsMod.ALBUM_COVER, com.customdiscs.ui.CoverRenderer::render);
        net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry.register(
            CustomDiscsMod.WALL_COVER, com.customdiscs.ui.WallCoverRenderer::new);
        BlockEntityRendererRegistry.register(
            CustomDiscsMod.RECORD_PLAYER_BLOCK_ENTITY, RecordPlayerRenderer::new);
        BlockEntityRendererRegistry.register(CustomDiscsMod.BOOMBOX_BLOCK_ENTITY, BoomboxRenderer::new);
        MenuScreens.register(CustomDiscsMod.DISC_RECORDER_MENU, DiscRecorderScreen::new);
        MenuScreens.register(CustomDiscsMod.BOOMBOX_MENU, BoomboxScreen::new);
        MenuScreens.register(CustomDiscsMod.RECORD_PLAYER_MENU, RecordPlayerScreen::new);
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            BukkitWorldModels.updateConnection(client.getConnection());
            ClientBoomboxController.tick();
            BukkitRadioClient.tick(client);
            BukkitRecordingClient.tick();
            LiveAudioClientManager.tick();
        });

        ColorProviderRegistry.ITEM.register((stack, tintIndex) -> {
            if (tintIndex != 1) return 0xFFFFFFFF;
            DiscTrackData data = stack.get(CustomDiscsMod.DISC_TRACK_DATA);
            return 0xFF000000 | (data != null ? data.labelColor() & 0xFFFFFF : CoverArt.DEFAULT_LABEL_COLOR);
        }, CustomDiscsMod.RECORDED_DISC);

        ClientPlayNetworking.registerGlobalReceiver(DiscNetworking.DownloadChunkS2C.TYPE, (payload, ctx) -> {
            boolean done = DiscCacheManager.clientCache().acceptChunk(
                payload.sha256(), payload.index(), payload.total(), payload.data()
            );
            if (done) {
                ctx.client().execute(() -> {
                    RecordPlayerCoverTextures.onCacheUpdated(payload.sha256());
                    ClientAudioController.onFileDownloaded(payload.sha256());
                    ClientBoomboxController.onFileDownloaded(payload.sha256());
                });
            }
        });

        ClientPlayNetworking.registerGlobalReceiver(DiscNetworking.PlayDiscS2C.TYPE, (payload, ctx) ->
            ctx.client().execute(() ->
                ClientAudioController.handlePlay(payload.pos(), payload.data(), payload.startTick())
            )
        );
        ClientPlayNetworking.registerGlobalReceiver(DiscNetworking.StopDiscS2C.TYPE, (payload, ctx) ->
            ctx.client().execute(() -> ClientAudioController.stop(payload.pos()))
        );
        ClientPlayNetworking.registerGlobalReceiver(DiscNetworking.BoomboxToggleS2C.TYPE, (payload, ctx) ->
            ctx.client().execute(() -> ClientBoomboxController.toggleActivePlayback(payload.boomboxId()))
        );
        ClientPlayNetworking.registerGlobalReceiver(DiscNetworking.StationToggleS2C.TYPE, (payload, ctx) ->
            ctx.client().execute(() -> RecordPlayerScreen.toggleOnlinePlayback(payload.pos()))
        );
        ClientPlayNetworking.registerGlobalReceiver(DiscNetworking.LiveAudioStartS2C.TYPE, (payload, ctx) ->
            ctx.client().execute(() -> LiveAudioClientManager.handleStart(payload))
        );
        ClientPlayNetworking.registerGlobalReceiver(DiscNetworking.LiveAudioChunkS2C.TYPE, (payload, ctx) ->
            ctx.client().execute(() -> LiveAudioClientManager.handleChunk(payload))
        );
        ClientPlayNetworking.registerGlobalReceiver(DiscNetworking.LiveAudioUpdateS2C.TYPE, (payload, ctx) ->
            ctx.client().execute(() -> LiveAudioClientManager.handleUpdate(payload))
        );
        ClientPlayNetworking.registerGlobalReceiver(DiscNetworking.LiveAudioStopS2C.TYPE, (payload, ctx) ->
            ctx.client().execute(() -> LiveAudioClientManager.handleStop(payload))
        );

        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
            client.execute(() -> {
                ClientAudioController.stopAll();
                ClientBoomboxController.handleDisconnect();
                BukkitRadioClient.stop();
                BukkitRecordingClient.reset();
                BukkitWorldModels.updateConnection(null);
                com.customdiscs.ui.BukkitDeviceUi.clear();
                LiveAudioClientManager.stopAll();
                com.customdiscs.ui.CoverRenderer.clear();
                RecordPlayerCoverTextures.clear();
            })
        );
    }
}
