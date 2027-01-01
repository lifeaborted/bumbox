package com.customdiscs.block;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.menu.BoomboxMenu;
import com.customdiscs.network.DiscNetworking;
import com.mojang.serialization.MapCodec;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerFactory;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.List;

public final class BoomboxBlock extends BaseEntityBlock {
    public static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;
    private static final int LEGACY_ROTATION = 16;
    private static final IntegerProperty ROTATION = IntegerProperty.create("rotation", 0, LEGACY_ROTATION);
    private static final MapCodec<BoomboxBlock> CODEC = simpleCodec(BoomboxBlock::new);

    private static final VoxelShape[] OUTLINES = new VoxelShape[16];

    static {
        for (int i = 0; i < OUTLINES.length; i++) {
            double radians = Math.toRadians(i * 22.5);
            OUTLINES[i] = Shapes.or(
                rotatedBox(.5, 0, 5.5, 15.5, 7.25, 10.875, radians),
                rotatedBox(2.25, 7.25, 8.25, 3.25, 10, 9.75, radians),
                rotatedBox(12.75, 7.25, 8.25, 13.75, 10, 9.75, radians),
                rotatedBox(2.25, 10, 8.25, 13.75, 11, 9.75, radians));
        }
    }

    private static VoxelShape rotatedBox(double x0, double y0, double z0, double x1, double y1, double z1,
                                         double radians) {
        double cos = Math.cos(radians);
        double sin = Math.sin(radians);
        double x = (x0 + x1) / 2 - 8;
        double z = (z0 + z1) / 2 - 8;
        double centerX = 8 + x * cos - z * sin;
        double centerZ = 8 + x * sin + z * cos;
        double halfX = (Math.abs(cos) * (x1 - x0) + Math.abs(sin) * (z1 - z0)) / 2;
        double halfZ = (Math.abs(sin) * (x1 - x0) + Math.abs(cos) * (z1 - z0)) / 2;
        return box(centerX - halfX, y0, centerZ - halfZ, centerX + halfX, y1, centerZ + halfZ);
    }

    public BoomboxBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH).setValue(ROTATION, LEGACY_ROTATION));
    }

    @Override
    protected MapCodec<BoomboxBlock> codec() {
        return CODEC;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, ROTATION);
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        int angle = Mth.floor(context.getRotation() / 22.5f + .5f) & 15;
        return defaultBlockState().setValue(ROTATION, angle);
    }

    public static int rotationIndex(BlockState state) {
        int angle = state.getValue(ROTATION);
        // Old saves only have the four-way facing property.
        return angle == LEGACY_ROTATION ? (state.getValue(FACING).get2DDataValue() * 4 + 8) & 15 : angle;
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(ROTATION, rotation.rotate(rotationIndex(state), 16));
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return state.setValue(ROTATION, mirror.mirror(rotationIndex(state), 16));
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return OUTLINES[rotationIndex(state)];
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.ENTITYBLOCK_ANIMATED;
    }

    @Override
    public BoomboxBlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new BoomboxBlockEntity(pos, state);
    }

    public static InteractionResult onAttack(Player player, Level level, InteractionHand hand, BlockPos pos,
                                             Direction side) {
        if (player.isSpectator() || !player.isShiftKeyDown()) return InteractionResult.PASS;
        BlockState state = level.getBlockState(pos);
        if (!state.is(CustomDiscsMod.BOOMBOX_BLOCK) && !state.is(CustomDiscsMod.RECORD_PLAYER_BLOCK)) {
            return InteractionResult.PASS;
        }
        if (level instanceof ServerLevel serverLevel) {
            if (!player.canInteractWithBlock(pos, 1.0) || !serverLevel.mayInteract(player, pos)) {
                return InteractionResult.FAIL;
            }
            if (state.is(CustomDiscsMod.RECORD_PLAYER_BLOCK)) {
                RecordPlayerBlock.togglePlaybackFromAttack(serverLevel, pos, state);
            } else if (level.getBlockEntity(pos) instanceof BoomboxBlockEntity boombox && !boombox.boomboxId().isEmpty()) {
                var packet = new DiscNetworking.BoomboxToggleS2C(boombox.boomboxId());
                for (ServerPlayer viewer : PlayerLookup.tracking(serverLevel, pos)) {
                    if (ServerPlayNetworking.canSend(viewer, DiscNetworking.BoomboxToggleS2C.TYPE)) {
                        ServerPlayNetworking.send(viewer, packet);
                    }
                }
            }
        }
        return InteractionResult.SUCCESS;
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof BoomboxBlockEntity boombox) {
            boombox.setItem(stack);
        }
    }

    @Override
    protected List<ItemStack> getDrops(BlockState state, LootParams.Builder loot) {
        if (loot.getOptionalParameter(LootContextParams.BLOCK_ENTITY) instanceof BoomboxBlockEntity boombox) {
            return List.of(boombox.item().copy());
        }
        return List.of(new ItemStack(CustomDiscsMod.BOOMBOX));
    }

    public static InteractionResult onUseBlock(Player player, Level level, InteractionHand hand, BlockHitResult hit) {
        BlockPos pos = hit.getBlockPos();
        if (player.isSpectator() || !player.isShiftKeyDown()
            || !level.getBlockState(pos).is(CustomDiscsMod.BOOMBOX_BLOCK)) return InteractionResult.PASS;
        if (!(level instanceof ServerLevel serverLevel)) return InteractionResult.SUCCESS;
        if (!player.canInteractWithBlock(pos, 1.0) || !serverLevel.mayInteract(player, pos)
            || !(level.getBlockEntity(pos) instanceof BoomboxBlockEntity boombox)
            || isMenuOpen(serverLevel, boombox)) return InteractionResult.FAIL;

        InteractionHand target = player.getMainHandItem().isEmpty() ? InteractionHand.MAIN_HAND
            : player.getOffhandItem().isEmpty() ? InteractionHand.OFF_HAND : hand;
        ItemStack held = player.getItemInHand(target);
        int freeSlot = held.isEmpty() ? -1 : player.getInventory().getFreeSlot();
        if (!held.isEmpty() && freeSlot < 0) {
            player.displayClientMessage(Component.translatable("message.customdiscs.boombox.no_space"), true);
            return InteractionResult.FAIL;
        }

        ItemStack stack = boombox.item().copy();
        if (!level.removeBlock(pos, false)) return InteractionResult.FAIL;
        if (freeSlot >= 0) player.getInventory().setItem(freeSlot, held);
        player.setItemInHand(target, stack);
        return InteractionResult.CONSUME;
    }

    private static boolean isMenuOpen(ServerLevel level, BoomboxBlockEntity boombox) {
        return level.players().stream().anyMatch(other ->
            other.containerMenu instanceof BoomboxMenu menu && menu.isFor(boombox));
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
                                               BlockHitResult hit) {
        if (!(level.getBlockEntity(pos) instanceof BoomboxBlockEntity boombox)) return InteractionResult.PASS;
        if (!(player instanceof ServerPlayer serverPlayer)) return InteractionResult.SUCCESS;
        if (isMenuOpen(serverPlayer.serverLevel(), boombox)) return InteractionResult.CONSUME;

        boombox.ensureId();
        serverPlayer.openMenu(new ExtendedScreenHandlerFactory<String>() {
            @Override
            public String getScreenOpeningData(ServerPlayer viewer) {
                return boombox.boomboxId();
            }

            @Override
            public Component getDisplayName() {
                return Component.translatable("container.customdiscs.boombox");
            }

            @Override
            public AbstractContainerMenu createMenu(int syncId, Inventory inventory, Player viewer) {
                return new BoomboxMenu(syncId, inventory, boombox);
            }
        });
        return InteractionResult.CONSUME;
    }
}
