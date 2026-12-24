package com.customdiscs.ui;

import com.customdiscs.block.RecordPlayerMenu;
import com.customdiscs.data.DiscTrackData;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;

import java.util.Locale;

/**
 * Простое меню-верстак нового проигрывателя: слот записанной пластинки,
 * сведения о треке и инвентарь игрока. Плеер запускается сам при установке
 * пластинки в слот.
 */
public final class RecordPlayerScreen extends AbstractContainerScreen<RecordPlayerMenu> {
    private static final int COLOR_PANEL = 0xFF0A1419;
    private static final int COLOR_BORDER = 0xFFB88A43;
    private static final int COLOR_PANEL_INNER = 0xFF17241F;
    private static final int COLOR_SLOT = 0xFF1A211D;
    private static final int COLOR_TEXT = 0xFFF6EEDC;
    private static final int COLOR_MUTED = 0xFFAEB7A9;
    private static final int COLOR_BRASS = 0xFFE4B75F;
    private static final int COLOR_ACCENT = 0xFF4FE0D1;

    public RecordPlayerScreen(RecordPlayerMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = RecordPlayerMenu.GUI_WIDTH;
        this.imageHeight = RecordPlayerMenu.GUI_HEIGHT;
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        int x = leftPos;
        int y = topPos;
        int w = imageWidth;
        int h = imageHeight;

        graphics.fill(x, y, x + w, y + h, COLOR_PANEL);
        graphics.renderOutline(x, y, w, h, COLOR_BORDER);
        graphics.fill(x + 6, y + 5, x + 9, y + 15, COLOR_BRASS);
        graphics.fill(x + 10, y + 11, x + w - 10, y + 83, COLOR_PANEL_INNER);
        graphics.renderOutline(x + 10, y + 11, w - 21, 73, 0xFF3C5B4E);
        graphics.fill(x + 10, y + 84, x + w - 10, y + 86, COLOR_BRASS);

        for (Slot slot : menu.slots) {
            int sx = x + slot.x;
            int sy = y + slot.y;
            graphics.fill(sx - 1, sy - 1, sx + 17, sy + 17, COLOR_SLOT);
            graphics.renderOutline(sx - 1, sy - 1, 19, 19, 0xFF566B5E);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(font, clip(title.getString(), 185), 14, 5, COLOR_TEXT, false);
        DiscTrackData data = menu.discData();
        int textX = 44;
        if (data == null) {
            graphics.drawString(font,
                clip(Component.translatable("gui.customdiscs.record_player.empty").getString(), 148),
                textX, 25, COLOR_TEXT, false);
            graphics.drawString(font,
                clip(Component.translatable("gui.customdiscs.record_player.empty.hint").getString(), 148),
                textX, 40, COLOR_MUTED, false);
            graphics.drawString(font,
                clip(Component.translatable("gui.customdiscs.record_player.hint").getString(), 148),
                textX, 56, COLOR_MUTED, false);
        } else {
            graphics.drawString(font, clip(data.title(), 148), textX, 20, COLOR_TEXT, false);
            graphics.drawString(font,
                clip(data.artist().isBlank()
                    ? Component.translatable("gui.customdiscs.record_player.unknown_artist").getString()
                    : data.artist(), 148),
                textX, 34, COLOR_MUTED, false);
            graphics.drawString(font, trackMeta(data), textX, 48, COLOR_MUTED, false);
            graphics.drawString(font,
                clip(Component.translatable("gui.customdiscs.record_player.playing").getString(), 148),
                textX, 64, COLOR_ACCENT, false);
        }
    }

    private static String trackMeta(DiscTrackData data) {
        int seconds = Math.max(0, data.durationSec());
        return String.format(Locale.ROOT, "%s • %d:%02d",
            data.source().toUpperCase(Locale.ROOT), seconds / 60, seconds % 60);
    }

    private String clip(String text, int maxWidth) {
        if (text == null) return "";
        if (font.width(text) <= maxWidth) return text;
        return font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("…"))) + "…";
    }
}
