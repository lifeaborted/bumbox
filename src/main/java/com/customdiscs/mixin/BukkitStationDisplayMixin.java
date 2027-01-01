package com.customdiscs.mixin;

import com.customdiscs.item.BukkitCreativeItems;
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
    @Inject(method = "renderInner(Lnet/minecraft/world/entity/Display$ItemDisplay;Lnet/minecraft/world/entity/Display$ItemDisplay$ItemRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;IF)V",
        at = @At("TAIL"))
    private void customdiscs$renderStationPanel(Display.ItemDisplay display, Display.ItemDisplay.ItemRenderState state,
                                               PoseStack poses, MultiBufferSource buffers, int light,
                                               float progress, CallbackInfo ci) {
        var tags = BukkitCreativeItems.tags(state.itemStack());
        if (tags.getString("customdiscs:kind").equals("PLAYER")
            && tags.contains("customdiscs:durations") && tags.getInt("customdiscs:station_part") == 0) {
            RecordPlayerRenderer.renderBukkitPanel(tags, poses, buffers, light, OverlayTexture.NO_OVERLAY);
        }
    }
}
