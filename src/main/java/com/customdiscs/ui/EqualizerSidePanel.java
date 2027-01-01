package com.customdiscs.ui;

import com.customdiscs.audio.ClientBoomboxController;
import com.customdiscs.audio.EqualizerPresets;
import com.customdiscs.audio.EqualizerState;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * Выдвижная боковая панель исключительно для 10-полосного эквалайзера (Vesper).
 * Без верхних табов — максимальная высота ползунков и удобная регулировка.
 */
public final class EqualizerSidePanel {
    public static final int GAP = 4;
    public static final int WIDTH = 160;
    public static final int HEIGHT = 156;

    private static final int BANDS_LEFT = 8;
    private static final int BANDS_RIGHT = WIDTH - 8;
    private static final int WELL_X = 6;
    private static final int WELL_Y = 55;
    private static final int WELL_W = WIDTH - 12;
    private static final int WELL_H = 85;
    private static final int BAND_TOP = 62;
    private static final int BAND_BOTTOM = 112;
    private static final int BAND_MID = (BAND_TOP + BAND_BOTTOM) / 2;

    /** Запоминает состояние сворачивания между открытиями и между устройствами. */
    private static boolean open = true;

    private int x;
    private int y;
    private int draggedBand = -1;

    private Button toggleBtn;
    private Button resetBtn;
    private Button presetBtn;

    public static boolean isOpen() {
        return open;
    }

    public static void toggle() {
        open = !open;
    }

    public void init(int panelX, int panelY, Consumer<Button> addWidget) {
        this.x = panelX;
        this.y = panelY;
        this.draggedBand = -1;

        toggleBtn = Button.builder(
            Component.translatable("gui.customdiscs.boombox.eq.off"),
            b -> ClientBoomboxController.toggleEnabled()
        ).bounds(panelX + 6, panelY + 17, 86, 16).build();

        resetBtn = Button.builder(
            Component.translatable("gui.customdiscs.boombox.reset"),
            b -> ClientBoomboxController.applyPreset(EqualizerPresets.Preset.FLAT)
        ).bounds(panelX + 96, panelY + 17, 58, 16).build();

        presetBtn = Button.builder(
            Component.translatable("gui.customdiscs.boombox.preset", ""),
            b -> ClientBoomboxController.cyclePreset()
        ).bounds(panelX + 6, panelY + 36, 148, 16).build();

        addWidget.accept(toggleBtn);
        addWidget.accept(resetBtn);
        addWidget.accept(presetBtn);
        syncWidgets();
    }

    public void syncWidgets() {
        EqualizerState eq = ClientBoomboxController.equalizer();
        if (toggleBtn != null) {
            toggleBtn.visible = open;
            toggleBtn.setMessage(Component.translatable(
                eq.enabled() ? "gui.customdiscs.boombox.eq.on" : "gui.customdiscs.boombox.eq.off"));
        }
        if (resetBtn != null) resetBtn.visible = open;
        if (presetBtn != null) {
            presetBtn.visible = open;
            String presetKey = eq.preset().equalsIgnoreCase(EqualizerState.CUSTOM_PRESET)
                ? "gui.customdiscs.boombox.preset.custom"
                : EqualizerPresets.byPresetName(eq.preset()).translationKey();
            presetBtn.setMessage(Component.translatable("gui.customdiscs.boombox.preset",
                Component.translatable(presetKey)));
        }
    }

    public boolean contains(double mouseX, double mouseY) {
        return open && mouseX >= x && mouseX < x + WIDTH && mouseY >= y && mouseY < y + HEIGHT;
    }

    public void render(GuiGraphics g, Font font, int mouseX, int mouseY) {
        if (!open) return;

        ModUiTheme.drawPanel(g, x, y, WIDTH, HEIGHT);
        ModUiTheme.drawHeaderAccent(g, x + 6, y + 4, 9, ModUiTheme.PEACH);
        g.drawString(font, "Эквалайзер", x + 12, y + 4, ModUiTheme.PEACH, false);

        ModUiTheme.drawWell(g, x + WELL_X, y + WELL_Y, WELL_W, WELL_H);

        EqualizerState eq = ClientBoomboxController.equalizer();
        boolean enabled = eq.enabled();

        for (int i = 1; i < EqualizerState.BAND_COUNT; i++) {
            int lineX = (int) Math.round(x + bandCenter(i) - (bandStep() / 2.0));
            g.fill(lineX, y + WELL_Y + 2, lineX + 1, y + WELL_Y + WELL_H - 2, ModUiTheme.PANEL_BG);
        }

        for (int band = 0; band < EqualizerState.BAND_COUNT; band++) {
            int cx = x + (int) Math.round(bandCenter(band));
            int top = y + BAND_TOP;
            int bottom = y + BAND_BOTTOM;
            int mid = y + BAND_MID;
            float gain = eq.gainDb(band);
            int valueY = Math.round(mid - gain * ((BAND_MID - BAND_TOP) / 12.0f));

            g.fill(cx - 1, top, cx + 2, bottom + 1, ModUiTheme.WELL_DARK);
            g.fill(cx - 4, mid, cx + 5, mid + 1, ModUiTheme.WELL_LIGHT);

            if (enabled) {
                int barColor = gain < 0 ? ModUiTheme.PEACH : ModUiTheme.MINT;
                if (valueY <= mid) {
                    g.fill(cx - 1, valueY, cx + 2, mid, barColor);
                } else {
                    g.fill(cx - 1, mid + 1, cx + 2, valueY + 1, barColor);
                }
                g.fill(cx - 4, valueY - 1, cx + 5, valueY + 2, ModUiTheme.TEXT);
            } else {
                g.fill(cx, Math.min(mid, valueY), cx + 1, Math.max(mid, valueY) + 1, ModUiTheme.DIM);
                g.fill(cx - 3, valueY - 1, cx + 4, valueY + 2, ModUiTheme.MUTED);
            }

            drawMicroCentered(g, font, EqualizerPresets.FREQUENCY_LABELS[band], cx, y + 119, 0.72f, ModUiTheme.MUTED);
            String valStr = String.format(Locale.ROOT, "%+.0f", gain);
            int valColor = enabled
                ? (gain > 0 ? ModUiTheme.MINT : gain < 0 ? ModUiTheme.PEACH : ModUiTheme.TEXT)
                : ModUiTheme.DIM;
            drawMicroCentered(g, font, valStr, cx, y + 129, 0.72f, valColor);
        }

        int hovered = draggedBand >= 0 ? draggedBand : hoveredBand(mouseX, mouseY);
        if (hovered >= 0) {
            String line = String.format(Locale.ROOT, "%s: %+.0f дБ", bandLabelFull(hovered), eq.gainDb(hovered));
            g.drawString(font, line, x + 8, y + 144, ModUiTheme.MINT, false);
        } else {
            g.drawString(font, "Колёсико/мышь ±12 дБ", x + 8, y + 144, ModUiTheme.MUTED, false);
        }
    }

    public boolean renderTooltip(GuiGraphics g, Font font, int mouseX, int mouseY) {
        if (!open) return false;
        int band = draggedBand >= 0 ? draggedBand : hoveredBand(mouseX, mouseY);
        if (band < 0) return false;
        EqualizerState eq = ClientBoomboxController.equalizer();
        String line = String.format(Locale.ROOT, "%s — %+.0f дБ", bandLabelFull(band), eq.gainDb(band));
        g.renderTooltip(font, Component.literal(line), mouseX, mouseY);
        return true;
    }

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!open || button != 0) return false;
        int band = hoveredBand(mouseX, mouseY);
        if (band >= 0) {
            draggedBand = band;
            applyBandFromMouse(band, mouseY);
            return true;
        }
        return false;
    }

    public boolean mouseDragged(double mouseX, double mouseY, int button) {
        if (draggedBand >= 0 && button == 0) {
            applyBandFromMouse(draggedBand, mouseY);
            return true;
        }
        return false;
    }

    public boolean mouseReleased(int button) {
        if (button == 0 && draggedBand >= 0) {
            draggedBand = -1;
            ClientBoomboxController.saveNow();
            return true;
        }
        return false;
    }

    public boolean mouseScrolled(double mouseX, double mouseY, double scrollY) {
        if (!open || scrollY == 0.0) return false;
        int band = hoveredBand(mouseX, mouseY);
        if (band < 0) return false;
        EqualizerState eq = ClientBoomboxController.equalizer();
        ClientBoomboxController.setBandGain(band, eq.gainDb(band) + (scrollY > 0 ? 1 : -1));
        return true;
    }

    private void applyBandFromMouse(int band, double mouseY) {
        double relY = mouseY - y;
        float db = (float) ((BAND_MID - relY) / ((BAND_MID - BAND_TOP) / 12.0));
        db = Math.max(-12.0f, Math.min(12.0f, Math.round(db)));
        ClientBoomboxController.setBandGain(band, db);
    }

    private int hoveredBand(double mouseX, double mouseY) {
        double rx = mouseX - x;
        double ry = mouseY - y;
        if (rx < BANDS_LEFT || rx >= BANDS_RIGHT) return -1;
        if (ry < WELL_Y || ry > WELL_Y + WELL_H) return -1;
        int band = (int) Math.floor((rx - BANDS_LEFT) / bandStep());
        return (band >= 0 && band < EqualizerState.BAND_COUNT) ? band : -1;
    }

    private static double bandStep() {
        return (BANDS_RIGHT - BANDS_LEFT) / (double) EqualizerState.BAND_COUNT;
    }

    private static double bandCenter(int band) {
        return BANDS_LEFT + (band + 0.5) * bandStep();
    }

    private static String bandLabelFull(int band) {
        float hz = EqualizerPresets.FREQUENCIES_HZ[band];
        return hz >= 1000.0f
            ? String.format(Locale.ROOT, "%.0f кГц", hz / 1000.0f)
            : String.format(Locale.ROOT, "%.0f Гц", hz);
    }

    private static void drawMicroCentered(GuiGraphics g, Font font, String text,
                                          int centerX, int y, float scale, int color) {
        var pose = g.pose();
        pose.pushPose();
        pose.translate(centerX, y, 0.0f);
        pose.scale(scale, scale, 1.0f);
        int w = font.width(text);
        g.drawString(font, text, -w / 2, 0, color, false);
        pose.popPose();
    }
}
