package com.customdiscs.block;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.menu.BoomboxMenu;
import com.customdiscs.network.DiscNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Поставленная в мире музыкальная станция / проигрыватель: принимает записанные
 * пластинки (одиночные/многотрековые) и альбомы с пластинками, автоматически
 * переключая треки для всех игроков в радиусе 64 блоков.
 */
public final class RecordPlayerBlockEntity extends BlockEntity implements Container {
    public static final int DISC_SLOT = 0;
    private static final double AUDIO_RADIUS = 64.0;

    private final NonNullList<ItemStack> items = NonNullList.withSize(1, ItemStack.EMPTY);
    private final Set<UUID> listeners = new HashSet<>();
    private boolean playing;
    private int trackIndex;
    private long ticksPlayed;

    public RecordPlayerBlockEntity(BlockPos pos, BlockState state) {
        super(CustomDiscsMod.RECORD_PLAYER_BLOCK_ENTITY, pos, state);
    }

    public List<DiscTrackData> playlist() {
        return BoomboxMenu.tracksOf(items.get(DISC_SLOT));
    }

    public DiscTrackData trackData() {
        List<DiscTrackData> list = playlist();
        if (list.isEmpty()) return null;
        int safe = Math.max(0, Math.min(list.size() - 1, trackIndex));
        return list.get(safe);
    }

    public boolean isPlaying() {
        return playing;
    }

    @Override
    public int getContainerSize() {
        return 1;
    }

    @Override
    public boolean isEmpty() {
        return items.get(DISC_SLOT).isEmpty();
    }

    @Override
    public ItemStack getItem(int slot) {
        return slot == DISC_SLOT ? items.get(slot) : ItemStack.EMPTY;
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        if (slot != DISC_SLOT || amount <= 0) return ItemStack.EMPTY;
        ItemStack current = items.get(DISC_SLOT);
        if (current.isEmpty()) return ItemStack.EMPTY;
        ItemStack removed = current.split(Math.min(amount, current.getCount()));
        if (current.isEmpty()) items.set(DISC_SLOT, ItemStack.EMPTY);
        contentChanged();
        return removed;
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        if (slot != DISC_SLOT) return ItemStack.EMPTY;
        ItemStack removed = items.get(DISC_SLOT);
        items.set(DISC_SLOT, ItemStack.EMPTY);
        return removed;
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        if (slot != DISC_SLOT) return;
        ItemStack old = items.get(DISC_SLOT);
        ItemStack next = stack.isEmpty() ? ItemStack.EMPTY : stack.copyWithCount(1);
        if (ItemStack.isSameItemSameComponents(old, next)) return;
        items.set(DISC_SLOT, next);
        contentChanged();
    }

    @Override
    public void clearContent() {
        if (items.get(DISC_SLOT).isEmpty()) return;
        items.set(DISC_SLOT, ItemStack.EMPTY);
        contentChanged();
    }

    @Override
    public boolean stillValid(Player player) {
        return Container.stillValidBlockEntity(this, player);
    }

    private void contentChanged() {
        if (level != null && !level.isClientSide) {
            List<DiscTrackData> list = playlist();
            if (!list.isEmpty()) {
                stopPlayback();
                playing = true;
                trackIndex = 0;
                ticksPlayed = 0L;
                listeners.clear();
            } else if (playing) {
                stopPlayback();
            }
        }
        setChanged();
    }

    /**
     * Серверный тик: рассылает старт/стоп звука слушателям и автоматически
     * переходит к следующему треку внутри многотрековой пластинки или альбома.
     */
    public static void serverTick(Level level, BlockPos pos, BlockState state,
                                  RecordPlayerBlockEntity be) {
        if (!(level instanceof ServerLevel serverLevel) || !be.playing) return;
        List<DiscTrackData> list = be.playlist();
        if (list.isEmpty()) {
            be.stopPlayback();
            be.setChanged();
            return;
        }
        if (be.trackIndex >= list.size()) {
            be.stopPlayback();
            be.setChanged();
            return;
        }
        DiscTrackData data = list.get(be.trackIndex);
        long limitTicks = Math.max(20L, data.durationSec() * 20L);
        if (be.ticksPlayed >= limitTicks) {
            int nextIndex = be.trackIndex + 1;
            if (nextIndex < list.size()) {
                be.stopListenersOnly(serverLevel, pos);
                be.trackIndex = nextIndex;
                be.ticksPlayed = 0L;
                be.playing = true;
                be.setChanged();
                return;
            }
            be.stopPlayback();
            be.setChanged();
            return;
        }

        if (be.ticksPlayed % 10L == 0L) {
            for (ServerPlayer player : serverLevel.players()) {
                boolean inRange = player.blockPosition().closerThan(pos, AUDIO_RADIUS);
                if (inRange && be.listeners.add(player.getUUID())) {
                    DiscNetworking.sendPlayToPlayer(player, pos, data, be.ticksPlayed);
                } else if (!inRange && be.listeners.remove(player.getUUID())) {
                    DiscNetworking.sendStopToPlayer(player, pos);
                }
            }
        }
        be.ticksPlayed++;
    }

    private void stopListenersOnly(ServerLevel serverLevel, BlockPos pos) {
        for (ServerPlayer player : serverLevel.players()) {
            if (listeners.remove(player.getUUID())) {
                DiscNetworking.sendStopToPlayer(player, pos);
            }
        }
        listeners.clear();
    }

    public void stopPlayback() {
        boolean wasPlaying = playing;
        playing = false;
        trackIndex = 0;
        ticksPlayed = 0L;
        if (wasPlaying && level instanceof ServerLevel serverLevel) {
            stopListenersOnly(serverLevel, worldPosition);
        }
        listeners.clear();
    }

    public void dropContents() {
        if (level == null || level.isClientSide) return;
        ItemStack stack = items.get(DISC_SLOT);
        if (!stack.isEmpty()) {
            Block.popResource(level, worldPosition, stack.copy());
            items.set(DISC_SLOT, ItemStack.EMPTY);
        }
    }

    @Override
    public void setRemoved() {
        stopPlayback();
        super.setRemoved();
    }

    @Override
    public void setChanged() {
        super.setChanged();
        if (level != null && !level.isClientSide) {
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_ALL);
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        ContainerHelper.saveAllItems(tag, items, registries);
        tag.putBoolean("Playing", playing);
        tag.putInt("TrackIndex", trackIndex);
        tag.putLong("TicksPlayed", ticksPlayed);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        ContainerHelper.loadAllItems(tag, items, registries);
        trackIndex = Math.max(0, tag.getInt("TrackIndex"));
        ticksPlayed = Math.max(0L, tag.getLong("TicksPlayed"));
        playing = !playlist().isEmpty()
            && (!tag.contains("Playing") || tag.getBoolean("Playing"));
        listeners.clear();
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        return saveWithoutMetadata(registries);
    }

    @Override
    public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
