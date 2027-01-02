package com.customdiscs.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

final class PlaybackButton extends Button {
    enum Icon {
        PREVIOUS("#...#", "#..##", "#.###", "#####", "#.###", "#..##", "#...#"),
        PLAY("#......", "###....", "#####..", "#######", "#####..", "###....", "#......"),
        PAUSE("##.##", "##.##", "##.##", "##.##", "##.##", "##.##", "##.##"),
        NEXT("#...#", "##..#", "###.#", "#####", "###.#", "##..#", "#...#"),
        STOP("#####", "#####", "#####", "#####", "#####"),
        SHUFFLE("......#..", "##...###.", "..#.#.###", "...#..##.", "..#.#.###", "##...###.", "......#.."),
        REPEAT(".......#.", ".########", "#......#.", "#.......#", ".#......#", "########.", ".#......."),
        LOADING(".###.", "#...#", "#.#.#", "#.###", ".###.");

        private final String[] pixels;

        Icon(String... pixels) {
            this.pixels = pixels;
        }
    }

    private Icon icon;
    private boolean selected;
    private String labelKey;

    PlaybackButton(int x, int y, int width, Icon icon, String labelKey, OnPress action) {
        super(x, y, width, 14, Component.empty(), action, DEFAULT_NARRATION);
        show(icon, labelKey);
    }

    void show(Icon icon, String labelKey) {
        this.icon = icon;
        if (labelKey.equals(this.labelKey)) return;
        this.labelKey = labelKey;
        Component label = Component.translatable(labelKey);
        setMessage(label);
        setTooltip(Tooltip.create(label));
    }

    void setSelected(boolean selected) {
        this.selected = selected;
    }

    @Override
    public void renderString(GuiGraphics graphics, Font font, int color) {
        String[] pixels = icon.pixels;
        int x = getX() + (getWidth() - pixels[0].length()) / 2;
        int y = getY() + (getHeight() - pixels.length) / 2;
        int ink = active && selected ? (color & 0xFF000000) | (ModUiTheme.MINT & 0xFFFFFF) : color;
        for (int row = 0; row < pixels.length; row++) {
            for (int col = 0; col < pixels[row].length(); col++) {
                if (pixels[row].charAt(col) == '#') {
                    graphics.fill(x + col, y + row, x + col + 1, y + row + 1, ink);
                }
            }
        }
    }
}
