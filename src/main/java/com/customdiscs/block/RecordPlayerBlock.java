package com.customdiscs.block;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.network.DiscNetworking;
import com.customdiscs.network.LiveAudioServerRelay;
import com.mojang.serialization.MapCodec;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerFactory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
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
import net.minecraft.world.level.BlockGetter;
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
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.EnumMap;
import java.util.Map;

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

    // Единый контур выделения для всей 2×2 станции (чтобы при наведении не подсвечивалась как 4 отдельных куба)
    private static final Map<Direction, Map<StationPart, VoxelShape>> OUTLINE_SHAPES = buildOutlineShapes();
    // Точная коллизия в пределах [0..1] каждой части (полный нижний корпус + тонкий центральный верхний монитор)
    private static final Map<Direction, Map<StationPart, VoxelShape>> COLLISION_SHAPES = buildCollisionShapes();

    private static VoxelShape rotatedBox(double x0, double y0, double z0,
                                         double x1, double y1, double z1, Direction facing) {
        double nx0, nz0, nx1, nz1;
        switch (facing) {
            case EAST -> {
                nx0 = 1.0 - z1; nx1 = 1.0 - z0;
                nz0 = x0;       nz1 = x1;
            }
            case SOUTH -> {
                nx0 = 1.0 - x1; nx1 = 1.0 - x0;
                nz0 = 1.0 - z1; nz1 = 1.0 - z0;
            }
            case WEST -> {
                nx0 = z0;       nx1 = z1;
                nz0 = 1.0 - x1; nz1 = 1.0 - x0;
            }
            default -> { // NORTH
                nx0 = x0; nx1 = x1;
                nz0 = z0; nz1 = z1;
            }
        }
        return Shapes.box(
            Math.min(nx0, nx1), Math.min(y0, y1), Math.min(nz0, nz1),
            Math.max(nx0, nx1), Math.max(y0, y1), Math.max(nz0, nz1)
        );
    }

    private static Map<Direction, Map<StationPart, VoxelShape>> buildOutlineShapes() {
        Map<Direction, Map<StationPart, VoxelShape>> map = new EnumMap<>(Direction.class);
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            Map<StationPart, VoxelShape> perPart = new EnumMap<>(StationPart.class);
            for (StationPart part : StationPart.values()) {
                double dx = part.right ? 1.0 : 0.0;
                double dy = part.upper ? -1.0 : 0.0;
                // Нижний 2×1 стерео-корпус (x = -15.5/16 .. +15.5/16, y = 0..1, z = 0.5/16 .. 15.5/16)
                VoxelShape lower = rotatedBox(
                    -15.5 / 16.0 + dx, 0.0 + dy, 0.5 / 16.0,
                     15.5 / 16.0 + dx, 1.0 + dy, 15.5 / 16.0, dir
                );
                // Верхний тонкий центральный 2×1 монитор (x = -15.2/16 .. +15.2/16, y = 1..1+14.8/16, z = 6.4/16 .. 9.6/16)
                VoxelShape upper = rotatedBox(
                    -15.2 / 16.0 + dx, 1.0 + dy, 6.4 / 16.0,
                     15.2 / 16.0 + dx, 1.0 + 14.8 / 16.0 + dy, 9.6 / 16.0, dir
                );
                perPart.put(part, Shapes.or(lower, upper));
            }
            map.put(dir, perPart);
        }
        return map;
    }

    private static Map<Direction, Map<StationPart, VoxelShape>> buildCollisionShapes() {
        Map<Direction, Map<StationPart, VoxelShape>> map = new EnumMap<>(Direction.class);
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            Map<StationPart, VoxelShape> perPart = new EnumMap<>(StationPart.class);
            perPart.put(StationPart.LOWER_LEFT,  rotatedBox(0.0,        0.0, 0.5 / 16.0, 15.5 / 16.0, 1.0,         15.5 / 16.0, dir));
            perPart.put(StationPart.LOWER_RIGHT, rotatedBox(0.5 / 16.0, 0.0, 0.5 / 16.0, 1.0,         1.0,         15.5 / 16.0, dir));
            perPart.put(StationPart.UPPER_LEFT,  rotatedBox(0.0,        0.0, 6.4 / 16.0, 15.2 / 16.0, 14.8 / 16.0,  9.6 / 16.0, dir));
            perPart.put(StationPart.UPPER_RIGHT, rotatedBox(0.8 / 16.0, 0.0, 6.4 / 16.0, 1.0,         14.8 / 16.0,  9.6 / 16.0, dir));
            map.put(dir, perPart);
        }
        return map;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return OUTLINE_SHAPES
            .getOrDefault(state.getValue(FACING), OUTLINE_SHAPES.get(Direction.NORTH))
            .getOrDefault(state.getValue(PART), Shapes.block());
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return COLLISION_SHAPES
            .getOrDefault(state.getValue(FACING), COLLISION_SHAPES.get(Direction.NORTH))
            .getOrDefault(state.getValue(PART), Shapes.block());
    }

    @Override
    protected VoxelShape getVisualShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return getCollisionShape(state, level, pos, context);
    }

    @Override
    protected VoxelShape getOcclusionShape(BlockState state, BlockGetter level, BlockPos pos) {
        return COLLISION_SHAPES
            .getOrDefault(state.getValue(FACING), COLLISION_SHAPES.get(Direction.NORTH))
            .getOrDefault(state.getValue(PART), Shapes.block());
    }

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

    public static void togglePlaybackFromAttack(ServerLevel level, BlockPos pos, BlockState state) {
        BlockPos origin = originPos(pos, state);
        if (level.getBlockEntity(origin) instanceof RecordPlayerBlockEntity station
            && !LiveAudioServerRelay.toggleStationAt(level, origin)) {
            station.handleControl(DiscNetworking.RecordPlayerControlC2S.ACTION_TOGGLE_PAUSE);
        }
    }

    /** Точный геометрический центр 2×2 станции (ровно посередине между левым и правым динамиками). */
    public static Vec3 stationCenter(Level level, BlockPos pos) {
        if (level != null && pos != null) {
            BlockState state = level.getBlockState(pos);
            if (state.is(CustomDiscsMod.RECORD_PLAYER_BLOCK) && state.hasProperty(FACING)) {
                BlockPos origin = originPos(pos, state);
                BlockPos right = partPos(origin, state.getValue(FACING), StationPart.LOWER_RIGHT);
                return new Vec3(
                    (origin.getX() + right.getX()) * 0.5 + 0.5,
                    origin.getY() + 0.75,
                    (origin.getZ() + right.getZ()) * 0.5 + 0.5
                );
            }
        }
        return pos == null ? Vec3.ZERO : new Vec3(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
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
