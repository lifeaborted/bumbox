package com.customdiscs.ui;

import net.minecraft.client.gui.GuiGraphics;

/**
 * Единая тема «Ванилла+ Dark» для всех окон мода (станок, бумбокс, станция,
 * аккаунты) и HUD: тёмный матовый графит с классическими фасками Minecraft,
 * утопленными слотами и чистыми акцентами (бирюза + латунь).
 */
public final class ModUiTheme {
    public static final int BORDER_OUTER = 0xFF090A0D;
    public static final int PANEL_BG = 0xFF1F2127;
    public static final int BEVEL_LIGHT = 0xFF363A45;
    public static final int BEVEL_DARK = 0xFF111216;

    public static final int WELL_BG = 0xFF15171C;
    public static final int WELL_DARK = 0xFF0C0D10;
    public static final int WELL_LIGHT = 0xFF2D313B;

    public static final int SLOT_BG = 0xFF16181E;
    public static final int SLOT_DARK = 0xFF0B0C0F;
    public static final int SLOT_LIGHT = 0xFF353944;

    public static final int ROW_EVEN = 0xFF171A20;
    public static final int ROW_ODD = 0xFF1B1E26;
    public static final int ROW_ACTIVE = 0xFF1E3A3D;

    public static final int TEXT = 0xFFECEEF2;
    public static final int MUTED = 0xFF98A0AE;
    public static final int DIM = 0xFF636A78;
    public static final int ACCENT = 0xFF45D4C6;
    public static final int ACCENT_DIM = 0xFF235C5D;
    public static final int BRASS = 0xFFE0B45C;
    public static final int WARN = 0xFFE4A15C;
    public static final int LIVE = 0xFFE84A5F;
    public static final int TRACK_BG = 0xFF0F1116;

    private ModUiTheme() {}

    /** Основной корпус окна в стиле Ванилла+ Dark (выпуклая рамка с 2px фаской). */
    public static void drawPanel(GuiGraphics g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, BORDER_OUTER);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, PANEL_BG);
        // Верхняя и левая светлые фаски
        g.fill(x + 1, y + 1, x + w - 2, y + 2, BEVEL_LIGHT);
        g.fill(x + 1, y + 1, x + 2, y + h - 2, BEVEL_LIGHT);
        // Нижняя и правая теневые фаски
        g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, BEVEL_DARK);
        g.fill(x + w - 2, y + 2, x + w - 1, y + h - 1, BEVEL_DARK);
    }

    /** Утопленная карточка/панель внутри окна. */
    public static void drawWell(GuiGraphics g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, WELL_BG);
        g.fill(x, y, x + w - 1, y + 1, WELL_DARK);
        g.fill(x, y, x + 1, y + h - 1, WELL_DARK);
        g.fill(x + 1, y + h - 1, x + w, y + h, WELL_LIGHT);
        g.fill(x + w - 1, y + 1, x + w, y + h, WELL_LIGHT);
    }

    /** Стандартный утопленный 18×18 слот инвентаря вокруг 16×16 координаты (slotX, slotY). */
    public static void drawSlot(GuiGraphics g, int slotX, int slotY) {
        int x = slotX - 1;
        int y = slotY - 1;
        g.fill(x, y, x + 18, y + 18, SLOT_BG);
        g.fill(x, y, x + 17, y + 1, SLOT_DARK);
        g.fill(x, y, x + 1, y + 17, SLOT_DARK);
        g.fill(x + 1, y + 17, x + 18, y + 18, SLOT_LIGHT);
        g.fill(x + 17, y + 1, x + 18, y + 18, SLOT_LIGHT);
    }

    /** Тонкая полоска прогресса/громкости в едином стиле. */
    public static void drawBar(GuiGraphics g, int x, int y, int w, int h, float ratio) {
        float clamped = Math.max(0.0f, Math.min(1.0f, ratio));
        g.fill(x, y, x + w, y + h, TRACK_BG);
        g.renderOutline(x, y, w, h, WELL_LIGHT);
        int fillW = Math.round((w - 2) * clamped);
        if (fillW > 0) {
            g.fill(x + 1, y + 1, x + 1 + fillW, y + h - 1, ACCENT);
        }
    }

    /** Компактная вертикальная метка заголовка. */
    public static void drawHeaderAccent(GuiGraphics g, int x, int y, int h, int color) {
        g.fill(x, y, x + 2, y + h, color);
    }
}
