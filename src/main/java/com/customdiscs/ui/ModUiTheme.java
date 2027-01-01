package com.customdiscs.ui;

import net.minecraft.client.gui.GuiGraphics;

/**
 * Единая тема «Vesper» для всех окон мода (станок, бумбокс, станция,
 * аккаунты) и 3D-экрана: глубокий угольный фон (#101010 / #161616 / #1C1C1C),
 * мягкий персиковый акцент (#FFC799) и мятно-бирюзовый (#99FFE4).
 */
public final class ModUiTheme {
    public static final int BORDER_OUTER = 0xFF101010;
    public static final int PANEL_BG = 0xFF161616;
    public static final int PANEL_ALT = 0xFF1C1C1C;
    public static final int BEVEL_LIGHT = 0xFF333333;
    public static final int BEVEL_DARK = 0xFF0A0A0A;

    public static final int WELL_BG = 0xFF1C1C1C;
    public static final int WELL_DARK = 0xFF101010;
    public static final int WELL_LIGHT = 0xFF2B2B2B;

    public static final int SLOT_BG = 0xFF1C1C1C;
    public static final int SLOT_DARK = 0xFF101010;
    public static final int SLOT_LIGHT = 0xFF2B2B2B;

    public static final int ROW_EVEN = 0xFF191919;
    public static final int ROW_ODD = 0xFF1C1C1C;
    public static final int ROW_ACTIVE = 0xFF232323;
    public static final int ROW_HOVER = 0xFF282828;

    public static final int TEXT = 0xFFFFFFFF;
    public static final int MUTED = 0xFFA0A0A0;
    public static final int DIM = 0xFF7E7E7E;
    public static final int PEACH = 0xFFFFC799;
    public static final int PEACH_HOVER = 0xFFFFCFA8;
    public static final int PEACH_DIM = 0xFFE6B99D;
    public static final int MINT = 0xFF99FFE4;
    public static final int MINT_DIM = 0xFF90B99F;
    public static final int ACCENT = 0xFFFFC799;
    public static final int ACCENT_DIM = 0xFF5A4535;
    public static final int BRASS = 0xFF99FFE4;
    public static final int WARN = 0xFFE6B99D;
    public static final int LIVE = 0xFFFF8080;
    public static final int TRACK_BG = 0xFF1C1C1C;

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
