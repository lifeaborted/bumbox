// src/main/java/com/customdiscs/mixin/JukeboxBlockEntityMixin.java
package com.customdiscs.mixin;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.DiscTrackData;
import com.customdiscs.network.DiscNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.JukeboxBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.JukeboxBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@Mixin(JukeboxBlockEntity.class)
public abstract class JukeboxBlockEntityMixin {
    @Shadow public abstract ItemStack getTheItem();

    @Unique private boolean customdiscs$playing = false;
    @Unique private long customdiscs$ticksPlayed = 0;
    @Unique private final Set<UUID> customdiscs$listeners = new HashSet<>();

    @Inject(method = "setTheItem", at = @At("TAIL"))
    private void onSetItem(ItemStack stack, CallbackInfo ci) {
        BlockEntity self = (BlockEntity) (Object) this;
        if (!(self.getLevel() instanceof ServerLevel level)) return;

        if (stack.has(CustomDiscsMod.DISC_TRACK_DATA)) {
            customdiscs$playing = true;
            customdiscs$ticksPlayed = 0;
            customdiscs$listeners.clear();
            level.setBlock(self.getBlockPos(), self.getBlockState().setValue(JukeboxBlock.HAS_RECORD, true), 3);
            level.updateNeighborsAt(self.getBlockPos(), self.getBlockState().getBlock());
        } else if (customdiscs$playing) {
            customdiscs$stop(level, self.getBlockPos());
        }
    }

    @Inject(method = "popOutTheItem", at = @At("HEAD"))
    private void onPopOut(CallbackInfo ci) {
        BlockEntity self = (BlockEntity) (Object) this;
        if (customdiscs$playing && self.getLevel() instanceof ServerLevel level) {
            customdiscs$stop(level, self.getBlockPos());
        }
    }

    @Inject(method = "canPlaceItem", at = @At("HEAD"), cancellable = true)
    private void onCanPlaceItem(int slot, ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
        if (stack.has(CustomDiscsMod.DISC_TRACK_DATA) && this.getTheItem().isEmpty()) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "getComparatorOutput", at = @At("HEAD"), cancellable = true)
    private void onComparatorOutput(CallbackInfoReturnable<Integer> cir) {
        if (customdiscs$playing) cir.setReturnValue(15);
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private static void onTick(Level level, BlockPos pos, BlockState state, JukeboxBlockEntity be, CallbackInfo ci) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        JukeboxBlockEntityMixin self = (JukeboxBlockEntityMixin) (Object) be;
        if (!self.customdiscs$playing) return;

        DiscTrackData data = be.getTheItem().get(CustomDiscsMod.DISC_TRACK_DATA);
        if (data == null || self.customdiscs$ticksPlayed >= data.durationSec() * 20L) {
            self.customdiscs$stop(serverLevel, pos);
            return;
        }

        if (self.customdiscs$ticksPlayed % 20L == 0) {
            serverLevel.gameEvent(GameEvent.JUKEBOX_PLAY, pos, GameEvent.Context.of(state));
            double color = serverLevel.random.nextInt(4) / 24.0;
            serverLevel.sendParticles(ParticleTypes.NOTE,
                pos.getX() + 0.5, pos.getY() + 1.2, pos.getZ() + 0.5, 0, color, 0.0, 0.0, 1.0);
        }

        if (self.customdiscs$ticksPlayed % 10L == 0) {
            for (ServerPlayer player : serverLevel.players()) {
                boolean inRange = player.blockPosition().closerThan(pos, 64.0);
                if (inRange && self.customdiscs$listeners.add(player.getUUID())) {
                    DiscNetworking.sendPlayToPlayer(player, pos, data, self.customdiscs$ticksPlayed);
                } else if (!inRange && self.customdiscs$listeners.remove(player.getUUID())) {
                    DiscNetworking.sendStopToPlayer(player, pos);
                }
            }
        }
        self.customdiscs$ticksPlayed++;
    }

    @Unique
    private void customdiscs$stop(ServerLevel level, BlockPos pos) {
        customdiscs$playing = false;
        customdiscs$ticksPlayed = 0;
        for (ServerPlayer player : level.players()) {
            if (customdiscs$listeners.contains(player.getUUID())) {
                DiscNetworking.sendStopToPlayer(player, pos);
            }
        }
        customdiscs$listeners.clear();
        level.gameEvent(GameEvent.JUKEBOX_STOP_PLAY, pos, GameEvent.Context.of(level.getBlockState(pos)));
        level.updateNeighborsAt(pos, level.getBlockState(pos).getBlock());
    }
}
