package com.customdiscs.ui;

import com.customdiscs.audio.BukkitRecordingClient;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;

public final class BukkitDeviceScreen extends ContainerScreen {
    public static final String PREFIX = "Custom Discs · ";
    private static final int ACTION_SLOTS = 27;
    private final String device;
    private Button transport;
    private EditBox file;

    public BukkitDeviceScreen(ChestMenu menu, Inventory inventory, String device) {
        super(menu, inventory, Component.literal(device));
        this.device = device;
    }

    @Override
    protected void init() {
        super.init();
        transport = null;
        file = null;
        if (device.equals("Станок записи пластинок")) {
            file = new EditBox(font, leftPos + 8, topPos + 23, 160, 18, Component.literal("Путь к файлу"));
            file.setMaxLength(1024);
            file.setHint(Component.literal("Путь к MP3, AAC или M4A"));
            addRenderableWidget(file);
            button("Запись", 11, 0, 1);
            button("Обложка", 13, 1, 1);
            button("Очистить", 15, 2, 1);
        } else {
            button("Добавить", 10, 0, 0);
            button("Извлечь", 12, 1, 0);
            if (!device.equals("Обложка альбома")) {
                transport = button("Играть", 14, 2, 0);
                button("Далее", 15, 0, 1);
                button("Антенна", 16, 1, 1);
            }
        }
    }

    private Button button(String text, int slot, int column, int row) {
        return addRenderableWidget(Button.builder(Component.literal(text), button -> {
            if (!menu.getSlot(slot).hasItem()) return;
            if (slot == 11 && file != null && file.getValue().isBlank()) {
                file.setFocused(true);
                setFocused(file);
                return;
            }
            slotClicked(menu.getSlot(slot), slot, 0, ClickType.PICKUP);
            if (slot == 11 && file != null) BukkitRecordingClient.prepare(file.getValue());
        }).bounds(leftPos + 8 + 54 * column, topPos + 23 + 22 * row, 52, 18).build());
    }

    @Override
    protected void containerTick() {
        super.containerTick();
        if (transport != null) {
            var control = menu.getSlot(14).getItem();
            transport.active = !control.isEmpty();
            if (transport.active) transport.setMessage(control.getHoverName());
        }
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        ModUiTheme.drawPanel(graphics, leftPos, topPos, imageWidth, imageHeight);
        ModUiTheme.drawHeaderAccent(graphics, leftPos + 5, topPos + 5, 11, ModUiTheme.ACCENT);
        for (int i = ACTION_SLOTS; i < menu.slots.size(); i++) {
            Slot slot = menu.getSlot(i);
            ModUiTheme.drawSlot(graphics, leftPos + slot.x, topPos + slot.y);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, title, 10, 6, ModUiTheme.TEXT, false);
        graphics.drawString(font, playerInventoryTitle, inventoryLabelX, inventoryLabelY, ModUiTheme.MUTED, false);
    }

    @Override
    protected void renderSlot(GuiGraphics graphics, Slot slot) {
        if (slot.index >= ACTION_SLOTS) super.renderSlot(graphics, slot);
    }

    @Override
    protected void renderTooltip(GuiGraphics graphics, int mouseX, int mouseY) {
        if (hoveredSlot == null || hoveredSlot.index >= ACTION_SLOTS) super.renderTooltip(graphics, mouseX, mouseY);
    }
}
