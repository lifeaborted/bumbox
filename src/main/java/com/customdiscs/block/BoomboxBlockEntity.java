package com.customdiscs.block;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.item.BoomboxItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;

public final class BoomboxBlockEntity extends BlockEntity {
    private ItemStack item = ItemStack.EMPTY;
    private String boomboxId = "";

    public BoomboxBlockEntity(BlockPos pos, BlockState state) {
        super(CustomDiscsMod.BOOMBOX_BLOCK_ENTITY, pos, state);
    }

    public ItemStack item() {
        if (item.isEmpty()) {
            // Blocks created by commands have no placement stack.
            item = new ItemStack(CustomDiscsMod.BOOMBOX);
        }
        return item;
    }

    public String boomboxId() {
        return boomboxId;
    }

    public void setItem(ItemStack stack) {
        item = stack.copyWithCount(1);
        ensureId();
    }

    public void ensureId() {
        BoomboxItem.ensureId(item());
        boomboxId = item.getOrDefault(CustomDiscsMod.BOOMBOX_ID, "");
        setChanged();
        if (level instanceof ServerLevel serverLevel) {
            serverLevel.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), Block.UPDATE_CLIENTS);
        }
    }

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (!item.isEmpty()) tag.put("item", item.save(registries));
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        item = ItemStack.parseOptional(registries, tag.getCompound("item"));
        boomboxId = tag.getString("boombox_id");
        if (item.is(CustomDiscsMod.BOOMBOX)) {
            boomboxId = item.getOrDefault(CustomDiscsMod.BOOMBOX_ID, "");
        } else {
            item = ItemStack.EMPTY;
        }
    }

    @Override
    public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag tag = new CompoundTag();
        tag.putString("boombox_id", boomboxId);
        return tag;
    }

    @Override
    public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
}
