package com.customdiscs.mixin;

import com.customdiscs.item.BukkitCreativeItems;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MultiPlayerGameMode.class)
abstract class CreativeModePacketMixin {
    @Inject(method = "handleCreativeModeItemAdd", at = @At("HEAD"), cancellable = true)
    private void customdiscs$convertSavedSlot(ItemStack stack, int slot, CallbackInfo callback) {
        ItemStack safe = customdiscs$compatible(stack);
        if (safe == stack) return;
        var player = Minecraft.getInstance().player;
        if (player != null && slot >= 0 && slot < player.inventoryMenu.slots.size()) {
            player.inventoryMenu.getSlot(slot).set(safe.copy());
        }
        callback.cancel();
        ((MultiPlayerGameMode) (Object) this).handleCreativeModeItemAdd(safe, slot);
    }

    @Inject(method = "handleCreativeModeItemDrop", at = @At("HEAD"), cancellable = true)
    private void customdiscs$convertCreativeDrop(ItemStack stack, CallbackInfo callback) {
        ItemStack safe = customdiscs$compatible(stack);
        if (safe == stack) return;
        callback.cancel();
        if (!safe.isEmpty()) ((MultiPlayerGameMode) (Object) this).handleCreativeModeItemDrop(safe);
    }

    private static ItemStack customdiscs$compatible(ItemStack stack) {
        var mode = BukkitCreativeItems.mode();
        if (mode == BukkitCreativeItems.Mode.FABRIC || stack.isEmpty()) return stack;
        if (mode == BukkitCreativeItems.Mode.BUKKIT) {
            ItemStack carrier = BukkitCreativeItems.carrier(stack);
            if (carrier != stack) return carrier;
        }
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace().equals("minecraft") ? stack : ItemStack.EMPTY;
    }
}
