// src/main/java/com/customdiscs/CustomDiscsMod.java
package com.customdiscs;

import com.customdiscs.block.BoomboxBlock;
import com.customdiscs.block.BoomboxBlockEntity;
import com.customdiscs.block.DiscRecorderBlock;
import com.customdiscs.block.DiscRecorderMenu;
import com.customdiscs.block.RecordPlayerBlock;
import com.customdiscs.block.RecordPlayerBlockEntity;
import com.customdiscs.block.RecordPlayerMenu;
import com.customdiscs.data.AlbumEntry;
import com.customdiscs.data.DiscCacheManager;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.data.ModConfig;
import com.customdiscs.item.AlbumCoverItem;
import com.customdiscs.item.AntennaUpgradeRecipe;
import com.customdiscs.item.BoomboxItem;
import com.customdiscs.item.PosterRecipe;
import com.customdiscs.item.RecordedDiscItem;
import com.customdiscs.item.WallCover;
import com.customdiscs.menu.BoomboxMenu;
import com.customdiscs.network.DiscNetworking;
import com.customdiscs.network.LiveAudioServerRelay;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.serialization.Codec;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerType;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.storage.LevelResource;

import java.util.ArrayList;
import java.util.List;

public class CustomDiscsMod implements ModInitializer {
    public static final String MOD_ID = "customdiscs";
    public static final int MAX_DISC_PLAYLIST_SIZE = 50;

    public static final DataComponentType<DiscTrackData> DISC_TRACK_DATA = Registry.register(
        BuiltInRegistries.DATA_COMPONENT_TYPE, id("track_data"),
        DataComponentType.<DiscTrackData>builder()
            .persistent(DiscTrackData.CODEC)
            .networkSynchronized(DiscTrackData.STREAM_CODEC)
            .build()
    );

    public static final DataComponentType<List<DiscTrackData>> DISC_PLAYLIST = Registry.register(
        BuiltInRegistries.DATA_COMPONENT_TYPE, id("disc_playlist"),
        DataComponentType.<List<DiscTrackData>>builder()
            .persistent(DiscTrackData.CODEC.listOf())
            .networkSynchronized(DiscTrackData.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_DISC_PLAYLIST_SIZE)))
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

    public static final DataComponentType<List<DiscTrackData>> BOOMBOX_PLAYLIST = Registry.register(
        BuiltInRegistries.DATA_COMPONENT_TYPE, id("boombox_playlist"),
        DataComponentType.<List<DiscTrackData>>builder()
            .persistent(DiscTrackData.CODEC.listOf())
            .networkSynchronized(DiscTrackData.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_DISC_PLAYLIST_SIZE)))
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

    public static final DataComponentType<Boolean> HAS_ANTENNA = Registry.register(
        BuiltInRegistries.DATA_COMPONENT_TYPE, id("has_antenna"),
        DataComponentType.<Boolean>builder()
            .persistent(Codec.BOOL)
            .networkSynchronized(ByteBufCodecs.BOOL)
            .build()
    );

    public static final Item RADIO_ANTENNA = Registry.register(
        BuiltInRegistries.ITEM, id("radio_antenna"),
        new Item(new Item.Properties().stacksTo(16))
    );

    public static final SimpleCraftingRecipeSerializer<AntennaUpgradeRecipe> ANTENNA_UPGRADE_RECIPE = Registry.register(
        BuiltInRegistries.RECIPE_SERIALIZER, id("antenna_upgrade"),
        new SimpleCraftingRecipeSerializer<>(AntennaUpgradeRecipe::new)
    );

    public static final Block BOOMBOX_BLOCK = Registry.register(
        BuiltInRegistries.BLOCK, id("boombox"),
        new BoomboxBlock(BlockBehaviour.Properties.of().instabreak().sound(SoundType.METAL).noOcclusion())
    );

    public static final Item BOOMBOX = Registry.register(
        BuiltInRegistries.ITEM, id("boombox"),
        new BoomboxItem(BOOMBOX_BLOCK, new Item.Properties())
    );

    public static final BlockEntityType<BoomboxBlockEntity> BOOMBOX_BLOCK_ENTITY = Registry.register(
        BuiltInRegistries.BLOCK_ENTITY_TYPE, id("boombox"),
        BlockEntityType.Builder.of(BoomboxBlockEntity::new, BOOMBOX_BLOCK).build(null)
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
    public static final DataComponentType<Integer> COVER_SIZE = Registry.register(
        BuiltInRegistries.DATA_COMPONENT_TYPE, id("cover_size"),
        DataComponentType.<Integer>builder().persistent(Codec.intRange(1, WallCover.MAX_POSTER_SIZE))
            .networkSynchronized(ByteBufCodecs.VAR_INT).build()
    );
    public static final DataComponentType<List<AlbumEntry>> ALBUM_DISCS = Registry.register(
        BuiltInRegistries.DATA_COMPONENT_TYPE, id("album_discs"),
        DataComponentType.<List<AlbumEntry>>builder()
            .persistent(AlbumEntry.CODEC.listOf())
            .networkSynchronized(AlbumEntry.STREAM_CODEC.apply(ByteBufCodecs.list(ModConfig.MAX_ALBUM_MAX_DISCS)))
            .build()
    );
    public static final Item ALBUM_COVER = Registry.register(
        BuiltInRegistries.ITEM, id("album_cover"), new AlbumCoverItem(new Item.Properties().stacksTo(16))
    );
    public static final SimpleCraftingRecipeSerializer<PosterRecipe> POSTER_RECIPE = Registry.register(
        BuiltInRegistries.RECIPE_SERIALIZER, id("album_poster"),
        new SimpleCraftingRecipeSerializer<>(PosterRecipe::new)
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
        new ExtendedScreenHandlerType<>(BoomboxMenu::new, ByteBufCodecs.stringUtf8(64))
    );

    public static final Block RECORD_PLAYER_BLOCK = Registry.register(
        BuiltInRegistries.BLOCK, id("record_player"),
        new RecordPlayerBlock(BlockBehaviour.Properties.of()
            .strength(2.5F).sound(SoundType.WOOD).noOcclusion())
    );

    public static final Item RECORD_PLAYER_ITEM = Registry.register(
        BuiltInRegistries.ITEM, id("record_player"),
        new BlockItem(RECORD_PLAYER_BLOCK, new Item.Properties()) {
            @Override
            public void appendHoverText(ItemStack stack, TooltipContext ctx, List<Component> lines,
                                        net.minecraft.world.item.TooltipFlag flag) {
                super.appendHoverText(stack, ctx, lines, flag);
                if (Boolean.TRUE.equals(stack.get(HAS_ANTENNA))) {
                    lines.add(Component.translatable("tooltip.customdiscs.antenna.badge")
                        .withStyle(net.minecraft.ChatFormatting.GOLD));
                }
            }
        }
    );

    public static final BlockEntityType<RecordPlayerBlockEntity> RECORD_PLAYER_BLOCK_ENTITY = Registry.register(
        BuiltInRegistries.BLOCK_ENTITY_TYPE, id("record_player"),
        BlockEntityType.Builder.of(RecordPlayerBlockEntity::new, RECORD_PLAYER_BLOCK).build(null)
    );

    public static final MenuType<RecordPlayerMenu> RECORD_PLAYER_MENU = Registry.register(
        BuiltInRegistries.MENU, id("record_player"),
        new ExtendedScreenHandlerType<>(RecordPlayerMenu::new, BlockPos.STREAM_CODEC)
    );

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
    }

    @Override
    public void onInitialize() {
        ModConfig.load();
        DiscNetworking.registerPayloads();
        AttackBlockCallback.EVENT.register(BoomboxBlock::onAttack);
        UseBlockCallback.EVENT.register(BoomboxBlock::onUseBlock);

        ItemGroupEvents.modifyEntriesEvent(CreativeModeTabs.REDSTONE_BLOCKS).register(e -> {
            e.accept(DISC_RECORDER_ITEM);
            e.accept(BOOMBOX);
            e.accept(RECORD_PLAYER_ITEM);
            e.accept(RADIO_ANTENNA);
        });
        ItemGroupEvents.modifyEntriesEvent(CreativeModeTabs.TOOLS_AND_UTILITIES).register(e ->
            e.addAfter(Items.MUSIC_DISC_PIGSTEP, BLANK_DISC)
        );

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, env) ->
            dispatcher.register(Commands.literal("customdiscs")
                .then(Commands.literal("albumlimit")
                    .executes(ctx -> {
                        ctx.getSource().sendSuccess(
                            () -> Component.literal("Лимит пластинок в альбоме: " + ModConfig.albumMaxDiscs()),
                            false
                        );
                        return ModConfig.albumMaxDiscs();
                    })
                    .then(Commands.argument("limit", IntegerArgumentType.integer(
                            ModConfig.MIN_ALBUM_MAX_DISCS, ModConfig.MAX_ALBUM_MAX_DISCS))
                        .executes(ctx -> {
                            int value = IntegerArgumentType.getInteger(ctx, "limit");
                            try {
                                ModConfig.setAlbumMaxDiscs(value);
                                ctx.getSource().sendSuccess(
                                    () -> Component.literal("Лимит пластинок в альбоме установлен: " + value),
                                    false
                                );
                                return value;
                            } catch (Exception e) {
                                ctx.getSource().sendFailure(Component.literal("Ошибка сохранения конфига: " + e.getMessage()));
                                return 0;
                            }
                        })
                    )
                )
            )
        );

        ServerLifecycleEvents.SERVER_STARTING.register(server ->
            DiscCacheManager.initServer(server.getWorldPath(LevelResource.ROOT))
        );
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            DiscNetworking.clearQueue();
            LiveAudioServerRelay.clearAll();
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            DiscNetworking.tickServerQueue(server);
            LiveAudioServerRelay.tick(server);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) ->
            LiveAudioServerRelay.handlePlayerDisconnect(handler.player)
        );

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
                    if (menu.writeTrackToSlot(payload.data(), payload.append())) {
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

        ServerPlayNetworking.registerGlobalReceiver(DiscNetworking.PrintCoverC2S.TYPE, (payload, ctx) ->
            ctx.server().execute(() -> {
                var player = ctx.player();
                if (player.containerMenu instanceof DiscRecorderMenu menu) {
                    menu.printCover(player);
                }
            })
        );

        ServerPlayNetworking.registerGlobalReceiver(DiscNetworking.ExtractAlbumDiscC2S.TYPE, (payload, ctx) ->
            ctx.server().execute(() -> {
                var player = ctx.player();
                var menu = player.containerMenu;
                if (menu.containerId != payload.syncId()) return;
                if (payload.slotIndex() < 0 || payload.slotIndex() >= menu.slots.size()) return;
                ItemStack carried = menu.getCarried();
                if (!carried.is(ALBUM_COVER) || carried.getCount() != 1) return;
                List<AlbumEntry> entries = carried.get(ALBUM_DISCS);
                if (entries == null || entries.isEmpty()) return;

                Slot slot = menu.slots.get(payload.slotIndex());
                if (slot.hasItem()) return;

                List<AlbumEntry> mutable = new ArrayList<>(entries);
                AlbumEntry popped = mutable.remove(mutable.size() - 1); // LIFO — последняя добавленная
                ItemStack disc = RecordedDiscItem.fromTracks(popped.tracks());
                if (disc.isEmpty() || !slot.mayPlace(disc)) return;

                if (mutable.isEmpty()) {
                    carried.remove(ALBUM_DISCS);
                } else {
                    carried.set(ALBUM_DISCS, List.copyOf(mutable));
                }
                slot.setByPlayer(disc);
                player.level().playSound(null, player.blockPosition(),
                    SoundEvents.BUNDLE_REMOVE_ONE, SoundSource.PLAYERS, 0.8f, 1.0f);
                menu.broadcastChanges();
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

        ServerPlayNetworking.registerGlobalReceiver(DiscNetworking.RecordPlayerControlC2S.TYPE, (payload, ctx) ->
            ctx.server().execute(() -> {
                var player = ctx.player();
                if (player.level().getBlockEntity(payload.pos()) instanceof RecordPlayerBlockEntity be
                    && player.blockPosition().closerThan(payload.pos(), 16.0)) {
                    be.handleControl(payload.action());
                }
            })
        );

        ServerPlayNetworking.registerGlobalReceiver(DiscNetworking.LiveAudioStartC2S.TYPE, (payload, ctx) ->
            ctx.server().execute(() -> LiveAudioServerRelay.handleStart(ctx.player(), payload))
        );
        ServerPlayNetworking.registerGlobalReceiver(DiscNetworking.LiveAudioChunkC2S.TYPE, (payload, ctx) ->
            ctx.server().execute(() -> LiveAudioServerRelay.handleChunk(ctx.player(), payload))
        );
        ServerPlayNetworking.registerGlobalReceiver(DiscNetworking.LiveAudioUpdateC2S.TYPE, (payload, ctx) ->
            ctx.server().execute(() -> LiveAudioServerRelay.handleUpdate(ctx.player(), payload))
        );
        ServerPlayNetworking.registerGlobalReceiver(DiscNetworking.LiveAudioStopC2S.TYPE, (payload, ctx) ->
            ctx.server().execute(() -> LiveAudioServerRelay.handleStop(ctx.player(), payload.streamId()))
        );
    }
}
