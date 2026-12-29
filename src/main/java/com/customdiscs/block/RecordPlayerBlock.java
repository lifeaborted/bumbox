package com.customdiscs.block;

import com.customdiscs.CustomDiscsMod;
import com.mojang.serialization.MapCodec;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerFactory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;

/**
 * 2×2 широкоформатная ретро-модерн музыкальная станция:
 * - LOWER_LEFT / LOWER_RIGHT: стерео-сабвуферы, дисковод и регуляторы;
 * - UPPER_LEFT / UPPER_RIGHT: широкий OLED-дисплей (слева обложка + прогресс-бар,
 *   справа прокручиваемая очередь с абсолютной нумерацией) и съёмная 3D-антенна на крыше.
 */
public final class RecordPlayerBlock extends BaseEntityBlock {
    public enum StationPart implements StringRepresentable {
        LOWER_LEFT("lower_left", false, false),
        LOWER_RIGHT("lower_right", true, false),
        UPPER_LEFT("upper_left", false, true),
        UPPER_RIGHT("upper_right", true, true);

        private final String serializedName;
        public final boolean right;
        public final boolean upper;

        StationPart(String serializedName, boolean right, boolean upper) {
            this.serializedName = serializedName;
            this.right = right;
            this.upper = upper;
        }

        @Override
        public String getSerializedName() {
            return serializedName;
        }

        public static StationPart of(boolean right, boolean upper) {
            if (upper) return right ? UPPER_RIGHT : UPPER_LEFT;
            return right ? LOWER_RIGHT : LOWER_LEFT;
        }
    }

    public static final MapCodec<RecordPlayerBlock> CODEC = simpleCodec(RecordPlayerBlock::new);
    public static final DirectionProperty FACING = HorizontalDirectionalBlock.FACING;
    public static final EnumProperty<StationPart> PART = EnumProperty.create("part", StationPart.class);

    public RecordPlayerBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any()
            .setValue(FACING, Direction.NORTH)
            .setValue(PART, StationPart.LOWER_LEFT));
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, PART);
    }

    /** Направление «вправо» при взгляде на лицевую сторону станции. */
    public static Direction rightDir(Direction facing) {
        return facing.getCounterClockWise();
    }

    /** Направление «влево» при взгляде на лицевую сторону станции. */
    public static Direction leftDir(Direction facing) {
        return facing.getClockWise();
    }

    /** Позиция конкретного блока 2×2 относительно базового LOWER_LEFT. */
    public static BlockPos partPos(BlockPos origin, Direction facing, StationPart part) {
        BlockPos p = origin;
        if (part.right) p = p.relative(rightDir(facing));
        if (part.upper) p = p.above();
        return p;
    }

    /** Возвращает позицию базового LOWER_LEFT блока, хранящего BlockEntity. */
    public static BlockPos originPos(BlockPos pos, BlockState state) {
        if (!state.hasProperty(PART) || !state.hasProperty(FACING)) return pos;
        StationPart part = state.getValue(PART);
        Direction facing = state.getValue(FACING);
        BlockPos p = pos;
        if (part.upper) p = p.below();
        if (part.right) p = p.relative(leftDir(facing));
        return p;
    }

    /** Проверяет, что все 4 блока 2×2 станции реально присутствуют в мире. */
    public static boolean isStructureComplete(Level level, BlockPos origin, Direction facing) {
        for (StationPart part : StationPart.values()) {
            BlockState s = level.getBlockState(partPos(origin, facing, part));
            if (!s.is(CustomDiscsMod.RECORD_PLAYER_BLOCK)
                || s.getValue(FACING) != facing
                || s.getValue(PART) != part) {
                return false;
            }
        }
        return true;
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        BlockPos origin = ctx.getClickedPos();
        Level level = ctx.getLevel();
        Direction facing = ctx.getHorizontalDirection().getOpposite();
        if (origin.getY() >= level.getMaxBuildHeight() - 1) return null;

        for (StationPart part : StationPart.values()) {
            if (part == StationPart.LOWER_LEFT) continue;
            BlockPos check = partPos(origin, facing, part);
            if (!level.isInWorldBounds(check) || !level.getBlockState(check).canBeReplaced(ctx)) {
                return null;
            }
        }
        return defaultBlockState()
            .setValue(FACING, facing)
            .setValue(PART, StationPart.LOWER_LEFT);
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        Direction facing = state.getValue(FACING);
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        for (StationPart part : StationPart.values()) {
            if (part == StationPart.LOWER_LEFT) continue;
            level.setBlock(partPos(pos, facing, part),
                state.setValue(PART, part), flags);
        }
        for (StationPart part : StationPart.values()) {
            BlockPos p = partPos(pos, facing, part);
            level.blockUpdated(p, this);
        }
        if (!level.isClientSide && Boolean.TRUE.equals(stack.get(CustomDiscsMod.HAS_ANTENNA))
            && level.getBlockEntity(pos) instanceof RecordPlayerBlockEntity be) {
            be.setItem(RecordPlayerBlockEntity.ANTENNA_SLOT, new ItemStack(CustomDiscsMod.RADIO_ANTENNA));
        }
    }

    @Override
    protected BlockState updateShape(BlockState state, Direction dir, BlockState neighborState,
                                     LevelAccessor level, BlockPos pos, BlockPos neighborPos) {
        StationPart part = state.getValue(PART);
        Direction facing = state.getValue(FACING);

        // Проверяем вертикального соседа внутри 2×2
        Direction vertDir = part.upper ? Direction.DOWN : Direction.UP;
        if (dir == vertDir) {
            StationPart expected = StationPart.of(part.right, !part.upper);
            if (!neighborState.is(this)
                || neighborState.getValue(FACING) != facing
                || neighborState.getValue(PART) != expected) {
                return Blocks.AIR.defaultBlockState();
            }
        }

        // Проверяем горизонтального соседа внутри 2×2
        Direction horizDir = part.right ? leftDir(facing) : rightDir(facing);
        if (dir == horizDir) {
            StationPart expected = StationPart.of(!part.right, part.upper);
            if (!neighborState.is(this)
                || neighborState.getValue(FACING) != facing
                || neighborState.getValue(PART) != expected) {
                return Blocks.AIR.defaultBlockState();
            }
        }
        return super.updateShape(state, dir, neighborState, level, pos, neighborPos);
    }

    @Override
    public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        if (!level.isClientSide) {
            StationPart brokenPart = state.getValue(PART);
            Direction facing = state.getValue(FACING);
            BlockPos origin = originPos(pos, state);
            int suppressFlags = Block.UPDATE_SUPPRESS_DROPS | Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
            for (StationPart part : StationPart.values()) {
                if (part == brokenPart) continue;
                BlockPos otherPos = partPos(origin, facing, part);
                BlockState otherState = level.getBlockState(otherPos);
                if (otherState.is(this)) {
                    level.setBlock(otherPos, Blocks.AIR.defaultBlockState(), suppressFlags);
                    level.blockUpdated(otherPos, Blocks.AIR);
                }
            }
        }
        return super.playerWillDestroy(level, pos, state, player);
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
                                              Player player, InteractionHand hand, BlockHitResult hit) {
        BlockPos basePos = originPos(pos, state);
        if (stack.is(CustomDiscsMod.RADIO_ANTENNA)
            && level.getBlockEntity(basePos) instanceof RecordPlayerBlockEntity be
            && !be.hasAntenna()) {
            if (!level.isClientSide) {
                be.setItem(RecordPlayerBlockEntity.ANTENNA_SLOT, new ItemStack(CustomDiscsMod.RADIO_ANTENNA));
                if (!player.getAbilities().instabuild) {
                    stack.shrink(1);
                }
                level.playSound(null, basePos, SoundEvents.COPPER_PLACE, SoundSource.BLOCKS, 1.0f, 1.2f);
                player.displayClientMessage(Component.translatable("tooltip.customdiscs.antenna.installed"), true);
            }
            return ItemInteractionResult.sidedSuccess(level.isClientSide);
        }
        return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
                                               Player player, BlockHitResult hit) {
        BlockPos basePos = originPos(pos, state);
        if (!(level.getBlockEntity(basePos) instanceof RecordPlayerBlockEntity)) {
            return InteractionResult.PASS;
        }
        if (!level.isClientSide) {
            MenuProvider provider = getMenuProvider(level.getBlockState(basePos), level, basePos);
            if (provider != null) player.openMenu(provider);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    protected MenuProvider getMenuProvider(BlockState state, Level level, BlockPos pos) {
        BlockPos basePos = originPos(pos, state);
        if (!(level.getBlockEntity(basePos) instanceof RecordPlayerBlockEntity be)) return null;
        return new ExtendedScreenHandlerFactory<BlockPos>() {
            @Override
            public BlockPos getScreenOpeningData(ServerPlayer player) {
                return basePos;
            }

            @Override
            public Component getDisplayName() {
                return Component.translatable("container.customdiscs.record_player");
            }

            @Override
            public AbstractContainerMenu createMenu(int syncId, Inventory inventory, Player player) {
                return new RecordPlayerMenu(syncId, inventory, be);
            }
        };
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState,
                            boolean movedByPiston) {
        if (!state.is(newState.getBlock())
            && state.getValue(PART) == StationPart.LOWER_LEFT
            && level.getBlockEntity(pos) instanceof RecordPlayerBlockEntity be) {
            be.stopPlayback();
            if (!level.isClientSide) be.dropContents();
        }
        super.onRemove(state, level, pos, newState, movedByPiston);
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return state.getValue(PART) == StationPart.LOWER_LEFT
            ? new RecordPlayerBlockEntity(pos, state)
            : null;
    }

    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state,
                                                                  BlockEntityType<T> type) {
        if (level.isClientSide || state.getValue(PART) != StationPart.LOWER_LEFT) return null;
        return createTickerHelper(type, CustomDiscsMod.RECORD_PLAYER_BLOCK_ENTITY,
            RecordPlayerBlockEntity::serverTick);
    }
}
