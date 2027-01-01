package com.customdiscs.mixin;

import com.customdiscs.item.BukkitCreativeItems;
import com.customdiscs.ui.BoomboxScreen;
import com.customdiscs.ui.BukkitDeviceScreen;
import com.customdiscs.ui.BukkitDeviceUi;
import com.customdiscs.ui.DiscRecorderScreen;
import com.customdiscs.ui.RecordPlayerScreen;
import com.customdiscs.block.DiscRecorderMenu;
import com.customdiscs.block.RecordPlayerMenu;
import com.customdiscs.menu.BoomboxMenu;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(Minecraft.class)
abstract class BukkitDeviceScreenMixin {
    @ModifyVariable(method = "setScreen", at = @At("HEAD"), argsOnly = true)
    private Screen customdiscs$useDeviceScreen(Screen screen) {
        if (!(screen instanceof ContainerScreen container) || screen instanceof BukkitDeviceScreen
            || container.getMenu().getRowCount() != 3 || BukkitCreativeItems.mode() != BukkitCreativeItems.Mode.BUKKIT) {
            return screen;
        }
        String title = screen.getTitle().getString();
        Minecraft client = (Minecraft) (Object) this;
        if (client.player == null) return screen;
        var chest = container.getMenu();
        var inventory = client.player.getInventory();
        if (title.startsWith(BukkitDeviceScreen.PREFIX)) {
            return new BukkitDeviceScreen(chest, inventory, title.substring(BukkitDeviceScreen.PREFIX.length()));
        }
        if (!title.startsWith(BukkitDeviceUi.TITLE_PREFIX) || !BukkitDeviceUi.supported()) return screen;
        String device = title.substring(BukkitDeviceUi.TITLE_PREFIX.length());
        var label = Component.literal(device);
        return switch (device) {
            case "Бумбокс" -> {
                var layout = new BoomboxMenu(chest.containerId, inventory, "");
                BukkitDeviceUi.bind(layout, chest);
                yield new BoomboxScreen(layout, inventory, label);
            }
            case "Проигрыватель Custom Discs" -> {
                var layout = new RecordPlayerMenu(chest.containerId, inventory, BlockPos.ZERO);
                BukkitDeviceUi.bind(layout, chest);
                yield new RecordPlayerScreen(layout, inventory, label);
            }
            case "Станок записи пластинок" -> {
                var layout = new DiscRecorderMenu(chest.containerId, inventory);
                BukkitDeviceUi.bind(layout, chest);
                yield new DiscRecorderScreen(layout, inventory, label);
            }
            default -> new BukkitDeviceScreen(chest, inventory, device);
        };
    }
}
