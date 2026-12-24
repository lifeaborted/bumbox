// src/main/java/com/customdiscs/CustomDiscsMod.java
package com.customdiscs;

import com.customdiscs.block.DiscRecorderBlock;
import com.customdiscs.block.DiscRecorderMenu;
import com.customdiscs.block.RecordPlayerBlock;
import com.customdiscs.block.RecordPlayerBlockEntity;
import com.customdiscs.block.RecordPlayerMenu;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.item.RecordedDiscItem;
import com.customdiscs.item.CoverPrint;
import com.customdiscs.item.AlbumCoverItem;
import com.customdiscs.item.BoomboxItem;
import com.customdiscs.item.WallCover;
import com.customdiscs.menu.BoomboxMenu;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
import net.minecraft.network.codec.ByteBufCodecs;
import com.mojang.serialization.Codec;
import com.customdiscs.network.DiscNetworking;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.storage.LevelResource;

public class CustomDiscsMod implements ModInitializer {
    public static final String MOD_ID = "customdiscs";

    public static final DataComponentType<DiscTrackData> DISC_TRACK_DATA = Registry.register(
        BuiltInRegistries.DATA_COMPONENT_TYPE, id("track_data"),
        DataComponentType.<DiscTrackData>builder()
            .persistent(DiscTrackData.CODEC)
            .networkSynchronized(DiscTrackData.STREAM_CODEC)
            .build()
    );

    public static final DataComponentType<String> BOOMBOX_ID = Registry.register(
        BuiltInRegistries.DATA_COMPONENT_TYPE, id("boombox_id"),
        DataComponentType.<String>builder()
            .persistent(Codec.STRING)
            .networkSynchronized(ByteBufCodecs.stringUtf8(64))
            .build()
    );

    public static final DataComponentType<DiscTrackData> BOOMBOX_TRACK = Registry.register(
        BuiltInRegistries.DATA_COMPONENT_TYPE, id("boombox_track"),
        DataComponentType.<DiscTrackData>builder()
            .persistent(DiscTrackData.CODEC)
            .networkSynchronized(DiscTrackData.STREAM_CODEC)
            .build()
    );

    public static final Item BLANK_DISC = Registry.register(
        BuiltInRegistries.ITEM, id("blank_disc"),
        new Item(new Item.Properties().stacksTo(16))
    );

    public static final Item RECORDED_DISC = Registry.register(
        BuiltInRegistries.ITEM, id("recorded_disc"),
        new RecordedDiscItem(new Item.Properties())
    );

    public static final Item BOOMBOX = Registry.register(
        BuiltInRegistries.ITEM, id("boombox"),
        new BoomboxItem(new Item.Properties())
    );

    public static final DataComponentType<String> COVER_IMAGE = Registry.register(
        BuiltInRegistries.DATA_COMPONENT_TYPE, id("cover_image"),
        DataComponentType.<String>builder().persistent(Codec.STRING)
            .networkSynchronized(ByteBufCodecs.stringUtf8(16384)).build()
    );
    public static final DataComponentType<String> COVER_HASH = Registry.register(
        BuiltInRegistries.DATA_COMPONENT_TYPE, id("cover_hash"),
        DataComponentType.<String>builder().persistent(Codec.STRING)
            .networkSynchronized(ByteBufCodecs.stringUtf8(64)).build()
    );
    public static final Item ALBUM_COVER = Registry.register(
        BuiltInRegistries.ITEM, id("album_cover"), new AlbumCoverItem(new Item.Properties().stacksTo(16))
    );
    public static final SimpleCraftingRecipeSerializer<CoverPrint> COVER_RECIPE = Registry.register(
        BuiltInRegistries.RECIPE_SERIALIZER, id("album_cover"), new SimpleCraftingRecipeSerializer<>(CoverPrint::new)
    );

    public static final EntityType<WallCover> WALL_COVER = Registry.register(
        BuiltInRegistries.ENTITY_TYPE, id("wall_cover"),
        EntityType.Builder.<WallCover>of(WallCover::new, MobCategory.MISC)
            .sized(1, 1).clientTrackingRange(10).updateInterval(Integer.MAX_VALUE)
            .build("customdiscs:wall_cover")
    );

    public static final Block DISC_RECORDER_BLOCK = Registry.register(
        BuiltInRegistries.BLOCK, id("disc_recorder"),
        new DiscRecorderBlock(BlockBehaviour.Properties.of().strength(2.0F).sound(SoundType.WOOD))
    );

    public static final Item DISC_RECORDER_ITEM = Registry.register(
        BuiltInRegistries.ITEM, id("disc_recorder"),
        new BlockItem(DISC_RECORDER_BLOCK, new Item.Properties())
    );

    public static final MenuType<DiscRecorderMenu> DISC_RECORDER_MENU = Registry.register(
        BuiltInRegistries.MENU, id("disc_recorder"),
        new MenuType<>(DiscRecorderMenu::new, FeatureFlags.VANILLA_SET)
    );

    public static final MenuType<BoomboxMenu> BOOMBOX_MENU = Registry.register(
        BuiltInRegistries.MENU, id("boombox"),
        new MenuType<>(BoomboxMenu::new, FeatureFlags.VANILLA_SET)
    );

    public static final Block RECORD_PLAYER_BLOCK = Registry.register(
        BuiltInRegistries.BLOCK, id("record_player"),
        new RecordPlayerBlock(BlockBehaviour.Properties.of()
            .strength(2.5F).sound(SoundType.WOOD).noOcclusion())
    );

    public static final Item RECORD_PLAYER_ITEM = Registry.register(
        BuiltInRegistries.ITEM, id("record_player"),
        new BlockItem(RECORD_PLAYER_BLOCK, new Item.Properties())
    );

    public static final BlockEntityType<RecordPlayerBlockEntity> RECORD_PLAYER_BLOCK_ENTITY = Registry.register(
        BuiltInRegistries.BLOCK_ENTITY_TYPE, id("record_player"),
        BlockEntityType.Builder.of(RecordPlayerBlockEntity::new, RECORD_PLAYER_BLOCK).build(null)
    );

    public static final MenuType<RecordPlayerMenu> RECORD_PLAYER_MENU = Registry.register(
        BuiltInRegistries.MENU, id("record_player"),
        new MenuType<>(RecordPlayerMenu::new, FeatureFlags.VANILLA_SET)
    );

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
    }

    @Override
    public void onInitialize() {
        DiscNetworking.registerPayloads();

        ItemGroupEvents.modifyEntriesEvent(CreativeModeTabs.FUNCTIONAL_BLOCKS).register(e -> {
            e.accept(DISC_RECORDER_ITEM);
            e.accept(BLANK_DISC);
            e.accept(BOOMBOX);
            e.accept(RECORD_PLAYER_ITEM);
        });

        ServerLifecycleEvents.SERVER_STARTING.register(server ->
            DiscCacheManager.initServer(server.getWorldPath(LevelResource.ROOT))
        );
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> DiscNetworking.clearQueue());
        ServerTickEvents.END_SERVER_TICK.register(DiscNetworking::tickServerQueue);

        ServerPlayNetworking.registerGlobalReceiver(DiscNetworking.UploadChunkC2S.TYPE, (payload, ctx) ->
            DiscCacheManager.serverCache().acceptChunk(
                payload.sha256(), payload.index(), payload.total(), payload.data()
            )
        );

        ServerPlayNetworking.registerGlobalReceiver(DiscNetworking.FinishRecordC2S.TYPE, (payload, ctx) ->
            ctx.server().execute(() -> {
                var player = ctx.player();
                if (!DiscCacheManager.serverCache().exists(payload.data().sha256())) return;
                if (player.containerMenu instanceof DiscRecorderMenu menu) {
                    if (menu.writeTrackToSlot(payload.data())) {
                        DiscNetworking.prePushToOtherPlayers(ctx.server(), player, payload.data().sha256());
                    }
                }
            })
        );

        ServerPlayNetworking.registerGlobalReceiver(DiscNetworking.ClearDiscC2S.TYPE, (payload, ctx) ->
            ctx.server().execute(() -> {
                if (ctx.player().containerMenu instanceof DiscRecorderMenu menu) {
                    menu.clearDiscToBlank();
                }
            })
        );

        ServerPlayNetworking.registerGlobalReceiver(DiscNetworking.RequestAudioC2S.TYPE, (payload, ctx) ->
            ctx.server().execute(() -> {
                byte[] bytes = DiscCacheManager.serverCache().readAllBytes(payload.sha256());
                if (bytes != null) {
                    DiscNetworking.enqueueFile(ctx.player(), payload.sha256(), bytes);
                }
            })
        );
    }
}
