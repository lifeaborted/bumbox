package com.customdiscs.item;

import com.customdiscs.CustomDiscsMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.*;

public class WallCover extends net.minecraft.world.entity.decoration.ItemFrame {
    public static final int MAX_POSTER_SIZE = 16;

    private static final EntityDataAccessor<Integer> DATA_SIZE =
        SynchedEntityData.defineId(WallCover.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Byte> DATA_TOP_DIR =
        SynchedEntityData.defineId(WallCover.class, EntityDataSerializers.BYTE);

    public WallCover(EntityType<? extends WallCover> type, Level level) {
        super(type, level);
        setInvisible(true);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_SIZE, 1);
        builder.define(DATA_TOP_DIR, (byte) Direction.NORTH.get2DDataValue());
    }

    public void place(BlockPos at, Direction direction, Direction topDir, ItemStack stack, int size) {
        this.pos = at;
        this.entityData.set(DATA_SIZE, Math.clamp(size, 1, MAX_POSTER_SIZE));
        this.entityData.set(DATA_TOP_DIR, (byte) normalizeTopDir(direction, topDir).get2DDataValue());
        setItem(stack.copyWithCount(1), false);
        setDirection(direction);
    }

    public int coverSize() {
        return this.entityData == null ? 1 : Math.clamp(this.entityData.get(DATA_SIZE), 1, MAX_POSTER_SIZE);
    }

    public Direction topDirection() {
        Direction dir = getDirection();
        if (dir == null || dir.getAxis().isHorizontal()) return Direction.UP;
        int idx = this.entityData == null ? Direction.NORTH.get2DDataValue() : (this.entityData.get(DATA_TOP_DIR) & 3);
        return Direction.from2DDataValue(idx);
    }

    private static Direction normalizeTopDir(Direction face, Direction topDir) {
        if (face == null || face.getAxis().isHorizontal()) return Direction.NORTH;
        if (topDir == null || !topDir.getAxis().isHorizontal()) return Direction.NORTH;
        return topDir;
    }

    /** Вектор "вправо" в плоскости обложки (образует правую тройку (uAxis, vAxis, dir)). */
    public static Direction uAxis(Direction dir, Direction topDir) {
        if (dir == Direction.UP) return topDir.getClockWise();
        if (dir == Direction.DOWN) return topDir.getCounterClockWise();
        return dir.getCounterClockWise();
    }

    /** Вектор "вверх" в плоскости обложки. */
    public static Direction vAxis(Direction dir, Direction topDir) {
        if (dir.getAxis().isVertical()) return topDir;
        return Direction.UP;
    }

    private static double axisExtent(Direction.Axis axis, Direction dir, int size) {
        return dir.getAxis() == axis ? 0.0625 : size;
    }

    @Override
    protected AABB calculateBoundingBox(BlockPos at, Direction dir) {
        int size = coverSize();
        Direction topDir = (dir.getAxis().isVertical() && this.entityData != null)
            ? Direction.from2DDataValue(this.entityData.get(DATA_TOP_DIR) & 3)
            : Direction.UP;
        Direction u = uAxis(dir, topDir);
        Direction v = vAxis(dir, topDir);

        Vec3 center = Vec3.atCenterOf(at)
            .relative(dir, -0.46875)
            .relative(u, (size - 1) * 0.5)
            .relative(v, (size - 1) * 0.5);
        return AABB.ofSize(
            center,
            axisExtent(Direction.Axis.X, dir, size),
            axisExtent(Direction.Axis.Y, dir, size),
            axisExtent(Direction.Axis.Z, dir, size)
        );
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if ((key.equals(DATA_SIZE) || key.equals(DATA_TOP_DIR)) && getDirection() != null && this.pos != null) {
            recalculateBoundingBox();
        }
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt("CoverSize", coverSize());
        tag.putByte("CoverTopDir", (byte) topDirection().get2DDataValue());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        if (tag.contains("CoverSize")) {
            this.entityData.set(DATA_SIZE, Math.clamp(tag.getInt("CoverSize"), 1, MAX_POSTER_SIZE));
        }
        if (tag.contains("CoverTopDir")) {
            this.entityData.set(DATA_TOP_DIR, (byte) (tag.getByte("CoverTopDir") & 3));
        }
        super.readAdditionalSaveData(tag);
        if (this.pos != null && getDirection() != null) {
            recalculateBoundingBox();
        }
    }

    @Override
    public boolean survives() {
        if (!super.survives()) return false;
        int size = coverSize();
        if (size <= 1) return true;
        Direction dir = getDirection();
        Direction topDir = topDirection();
        Direction u = uAxis(dir, topDir);
        Direction v = vAxis(dir, topDir);
        for (int du = 0; du < size; du++) {
            for (int dv = 0; dv < size; dv++) {
                BlockPos cell = this.pos.relative(u, du).relative(v, dv);
                BlockPos support = cell.relative(dir.getOpposite());
                if (!level().getBlockState(support).isFaceSturdy(level(), support, dir)) {
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    public InteractionResult interact(Player player, InteractionHand hand) {
        if (!player.isShiftKeyDown()) return InteractionResult.PASS;
        ItemStack held = player.getItemInHand(hand);
        if (!held.is(CustomDiscsMod.ALBUM_COVER)) return InteractionResult.PASS;

        ItemStack current = getItem();
        if (ItemStack.isSameItemSameComponents(held, current)) return InteractionResult.PASS;

        if (!level().isClientSide) {
            ItemStack replacement = held.copyWithCount(1);
            int size = coverSize();
            int needed = size * size;

            if (!player.getAbilities().instabuild) {
                int available = countMatching(player, replacement);
                if (available < needed) {
                    player.displayClientMessage(
                        net.minecraft.network.chat.Component.literal(
                            "Для замены " + size + "×" + size + " нужно обложек: " + needed + " (есть: " + available + ")"
                        ),
                        true
                    );
                    return InteractionResult.FAIL;
                }
                consumeMatching(player, hand, replacement, needed);
                giveBackStacks(player, current, needed);
            }

            setItem(replacement, false);
            playPlacementSound();
        }
        return InteractionResult.sidedSuccess(level().isClientSide);
    }

    private static int countMatching(Player player, ItemStack template) {
        int total = 0;
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && ItemStack.isSameItemSameComponents(s, template)) {
                total += s.getCount();
            }
        }
        return total;
    }

    private static void consumeMatching(Player player, InteractionHand hand, ItemStack template, int amount) {
        int left = amount;
        ItemStack held = player.getItemInHand(hand);
        if (!held.isEmpty() && ItemStack.isSameItemSameComponents(held, template)) {
            int take = Math.min(left, held.getCount());
            held.shrink(take);
            left -= take;
        }
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize() && left > 0; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && ItemStack.isSameItemSameComponents(s, template)) {
                int take = Math.min(left, s.getCount());
                s.shrink(take);
                left -= take;
            }
        }
        inv.setChanged();
    }

    private static void giveBackStacks(Player player, ItemStack template, int amount) {
        if (template.isEmpty() || amount <= 0) return;
        int left = amount;
        int maxStack = Math.max(1, template.getMaxStackSize());
        while (left > 0) {
            int take = Math.min(left, maxStack);
            player.getInventory().placeItemBackInInventory(template.copyWithCount(take));
            left -= take;
        }
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (isInvulnerableTo(source)) return false;
        if (!level().isClientSide) {
            dropItem(source.getEntity());
            discard();
        }
        return true;
    }

    @Override
    public void dropItem(Entity attacker) {
        if (!level().isClientSide
            && level().getGameRules().getBoolean(GameRules.RULE_DOENTITYDROPS)
            && !(attacker instanceof Player p && p.getAbilities().instabuild)) {
            ItemStack single = getItem();
            if (!single.isEmpty()) {
                int remaining = coverSize() * coverSize();
                int maxStack = Math.max(1, single.getMaxStackSize());
                while (remaining > 0) {
                    int take = Math.min(remaining, maxStack);
                    spawnAtLocation(single.copyWithCount(take));
                    remaining -= take;
                }
            }
        }
    }

    @Override
    public ItemStack getPickResult() {
        return getItem().copy();
    }

    private static long pack(int u, int v) {
        return (((long) u) << 32) ^ (v & 0xFFFFFFFFL);
    }

    private static int axisDot(BlockPos delta, Direction axis) {
        return delta.getX() * axis.getStepX()
            + delta.getY() * axis.getStepY()
            + delta.getZ() * axis.getStepZ();
    }

    /** Автоматически объединяет одинаковые обложки, образующие полный квадрат NxN на одной плоскости. */
    public static void tryMerge(WallCover placed) {
        Level level = placed.level();
        if (level.isClientSide || placed.isRemoved()) return;

        Direction dir = placed.getDirection();
        Direction topDir = placed.topDirection();
        Direction u = uAxis(dir, topDir);
        Direction v = vAxis(dir, topDir);
        ItemStack template = placed.getItem().copyWithCount(1);
        if (template.isEmpty()) return;

        BlockPos origin = placed.getPos();
        int planeCoord = origin.get(dir.getAxis());

        boolean mergedAny = true;
        while (mergedAny) {
            mergedAny = false;
            AABB search = new AABB(origin).inflate(MAX_POSTER_SIZE);
            List<WallCover> candidates = level.getEntitiesOfClass(WallCover.class, search, e -> {
                if (e.isRemoved()) return false;
                if (e.getDirection() != dir) return false;
                if (e.getPos().get(dir.getAxis()) != planeCoord) return false;
                if (dir.getAxis().isVertical() && e.topDirection() != topDir) return false;
                return ItemStack.isSameItemSameComponents(template, e.getItem());
            });

            if (candidates.size() < 2) return;

            record Placement(WallCover entity, int eu, int ev, int es) {}
            Map<Long, Placement> grid = new HashMap<>();
            int minU = 0, maxU = 0, minV = 0, maxV = 0;

            for (WallCover e : candidates) {
                BlockPos delta = e.getPos().subtract(origin);
                int eu = axisDot(delta, u);
                int ev = axisDot(delta, v);
                int es = e.coverSize();
                Placement p = new Placement(e, eu, ev, es);
                for (int du = 0; du < es; du++) {
                    for (int dv = 0; dv < es; dv++) {
                        int cu = eu + du;
                        int cv = ev + dv;
                        grid.put(pack(cu, cv), p);
                        if (cu < minU) minU = cu;
                        if (cu > maxU) maxU = cu;
                        if (cv < minV) minV = cv;
                        if (cv > maxV) maxV = cv;
                    }
                }
            }

            int maxSide = Math.min(MAX_POSTER_SIZE, (int) Math.floor(Math.sqrt(grid.size())));
            outer:
            for (int side = maxSide; side >= 2; side--) {
                int suStart = Math.max(minU, 1 - side);
                int suEnd = Math.min(0, maxU - side + 1);
                int svStart = Math.max(minV, 1 - side);
                int svEnd = Math.min(0, maxV - side + 1);

                for (int su = suStart; su <= suEnd; su++) {
                    for (int sv = svStart; sv <= svEnd; sv++) {
                        Set<WallCover> toMerge = new HashSet<>();
                        boolean valid = true;

                        for (int du = 0; du < side && valid; du++) {
                            for (int dv = 0; dv < side; dv++) {
                                Placement p = grid.get(pack(su + du, sv + dv));
                                if (p == null) {
                                    valid = false;
                                    break;
                                }
                                // Нельзя разрезать уже объединённый квадрат пополам
                                if (p.eu < su || p.eu + p.es > su + side || p.ev < sv || p.ev + p.es > sv + side) {
                                    valid = false;
                                    break;
                                }
                                toMerge.add(p.entity);
                            }
                        }

                        if (valid && toMerge.size() >= 2) {
                            BlockPos anchor = origin.relative(u, su).relative(v, sv);
                            for (WallCover old : toMerge) {
                                old.discard();
                            }
                            WallCover merged = new WallCover(CustomDiscsMod.WALL_COVER, level);
                            merged.place(anchor, dir, topDir, template, side);
                            level.addFreshEntity(merged);
                            merged.playPlacementSound();
                            origin = anchor;
                            mergedAny = true;
                            break outer;
                        }
                    }
                }
            }
        }
    }
}
