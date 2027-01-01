package com.customdiscs.mixin;

import com.customdiscs.CustomDiscsMod;
import com.customdiscs.data.AlbumEntry;
import com.customdiscs.network.DiscNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Позволяет извлекать пластинки из альбома в обратном порядке (LIFO):
 * возьмите альбом на курсор и нажмите Ctrl + ЛКМ по пустому слоту инвентаря.
 */
@Mixin(AbstractContainerScreen.class)
public abstract class AbstractContainerScreenMixin {
    @Shadow @Final protected AbstractContainerMenu menu;

    @Inject(method = "slotClicked", at = @At("HEAD"), cancellable = true)
    private void customdiscs$extractAlbumDisc(Slot slot, int slotId, int button, ClickType clickType, CallbackInfo ci) {
        if (com.customdiscs.ui.BukkitDeviceUi.click(menu, slotId, button, clickType)) {
            ci.cancel();
            return;
        }
        if (slot == null || slot.hasItem()) return;
        if (slotId < 0 || slotId >= this.menu.slots.size()) return;
        if (clickType != ClickType.PICKUP || button != 0) return;
        if (!Screen.hasControlDown()) return;

        ItemStack carried = this.menu.getCarried();
        if (!carried.is(CustomDiscsMod.ALBUM_COVER) || carried.getCount() != 1) return;

        List<AlbumEntry> entries = carried.get(CustomDiscsMod.ALBUM_DISCS);
        if (entries == null || entries.isEmpty()) return;

        // Используем slotId (индекс в menu.slots), а не container-локальный slot.index!
        ClientPlayNetworking.send(new DiscNetworking.ExtractAlbumDiscC2S(this.menu.containerId, slotId));
        ci.cancel();
    }
}
