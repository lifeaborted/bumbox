package com.customdiscs.mixin;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.block.RecordPlayerBlock;
import com.customdiscs.item.BukkitCreativeItems;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ItemRenderer.class)
abstract class BukkitItemRendererMixin {
    @Inject(method = "getModel", at = @At("HEAD"), cancellable = true)
    private void customdiscs$bukkitItemModel(ItemStack stack, Level level, LivingEntity entity, int seed,
                                           CallbackInfoReturnable<BakedModel> result) {
        if (!stack.has(DataComponents.CUSTOM_DATA)) return;
        var tags = BukkitCreativeItems.tags(stack);
        String kind = tags.getString("customdiscs:kind");
        if (kind.equals("PLAYER") && tags.contains("customdiscs:station_part")
            && tags.getBoolean("customdiscs:world_model")) {
            int part = tags.getInt("customdiscs:station_part");
            var state = CustomDiscsMod.RECORD_PLAYER_BLOCK.defaultBlockState()
                .setValue(RecordPlayerBlock.PART, RecordPlayerBlock.StationPart.of((part & 1) != 0, (part & 2) != 0));
            result.setReturnValue(Minecraft.getInstance().getBlockRenderer().getBlockModel(state));
            return;
        }
        String model = switch (kind) {
            case "BOOMBOX" -> "boombox";
            case "PLAYER" -> "record_player";
            case "RECORDER" -> "disc_recorder";
            case "BLANK" -> "blank_disc";
            case "DISC" -> "recorded_disc";
            case "ANTENNA" -> "radio_antenna";
            default -> null;
        };
        if (model == null) return;
        var renderer = (ItemRenderer) (Object) this;
        result.setReturnValue(renderer.getItemModelShaper().getModelManager()
            .getModel(ModelResourceLocation.inventory(CustomDiscsMod.id(model))));
    }
}
