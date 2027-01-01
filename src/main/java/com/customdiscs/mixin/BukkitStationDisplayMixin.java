package com.customdiscs.mixin;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.block.RecordPlayerBlock;
import com.customdiscs.item.BukkitCreativeItems;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import com.customdiscs.ui.RecordPlayerRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.DisplayRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.Display;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(DisplayRenderer.ItemDisplayRenderer.class)
abstract class BukkitStationDisplayMixin {
    @Inject(method = "renderInner(Lnet/minecraft/world/entity/Display$ItemDisplay;Lnet/minecraft/world/entity/Display$ItemDisplay$ItemRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;IF)V", at = @At("HEAD"), cancellable = true)
    private void customdiscs$hideStaleModel(Display.ItemDisplay display, Display.ItemDisplay.ItemRenderState state,
                                          PoseStack poses, MultiBufferSource buffers, int light,
                                          float progress, CallbackInfo ci) {
        if (!BukkitCreativeItems.tags(state.itemStack()).getBoolean("customdiscs:world_model")) return;
        var pos = display.blockPosition();
        var level = display.level();
        var block = level.getBlockState(pos);
        if (!block.is(Blocks.BARRIER) && !block.is(Blocks.JUKEBOX) && !block.is(Blocks.BARREL)) {
            ci.cancel();
            return;
        }
        for (var candidate : level.getEntitiesOfClass(Display.ItemDisplay.class, new AABB(pos),
            other -> other.getId() > display.getId() && other.blockPosition().equals(pos))) {
            if (BukkitCreativeItems.tags(candidate.getItemStack()).getBoolean("customdiscs:world_model")) {
                ci.cancel();
                return;
            }
        }
    }

    @Inject(method = "renderInner(Lnet/minecraft/world/entity/Display$ItemDisplay;Lnet/minecraft/world/entity/Display$ItemDisplay$ItemRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;IF)V",
        at = @At("TAIL"))
    private void customdiscs$renderStationPanel(Display.ItemDisplay display, Display.ItemDisplay.ItemRenderState state,
                                               PoseStack poses, MultiBufferSource buffers, int light,
                                               float progress, CallbackInfo ci) {
        var tags = BukkitCreativeItems.tags(state.itemStack());
        if (!tags.getBoolean("customdiscs:world_model")) return;
        String kind = tags.getString("customdiscs:kind");
        if (kind.equals("PLAYER") && tags.contains("customdiscs:durations") && tags.getInt("customdiscs:station_part") == 0) {
            RecordPlayerRenderer.renderBukkitPanel(tags, poses, buffers, light, OverlayTexture.NO_OVERLAY);
        }

        BlockState model;
        if (kind.equals("PLAYER") && tags.contains("customdiscs:station_part")) {
            int part = tags.getInt("customdiscs:station_part");
            model = CustomDiscsMod.RECORD_PLAYER_BLOCK.defaultBlockState().setValue(RecordPlayerBlock.PART,
                RecordPlayerBlock.StationPart.of((part & 1) != 0, (part & 2) != 0));
        } else if (kind.equals("RECORDER")) {
            model = CustomDiscsMod.DISC_RECORDER_BLOCK.defaultBlockState();
        } else {
            return;
        }

        var client = Minecraft.getInstance();
        if (client.level == null) return;
        var pos = display.blockPosition();
        var levels = ((BukkitBreakingProgressAccessor) client.levelRenderer).customdiscs$destructionProgress();
        var hits = levels.get(pos.asLong());
        if (hits == null || hits.isEmpty()) return;
        int stage = hits.last().getProgress();
        if (stage < 0 || stage >= ModelBakery.DESTROY_TYPES.size()) return;
        poses.pushPose();
        poses.translate(-0.5, -0.5, -0.5);
        var layer = client.renderBuffers().crumblingBufferSource().getBuffer(ModelBakery.DESTROY_TYPES.get(stage));
        var decal = new SheetedDecalTextureGenerator(layer, poses.last(), 1.0f);
        client.getBlockRenderer().renderBreakingTexture(model, pos, client.level, poses, decal);
        poses.popPose();
    }
}
