package dev.nightmatica.compat;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
//#if MC >= 260100
import net.minecraft.client.gui.GuiGraphicsExtractor;
//#else
import net.minecraft.client.gui.GuiGraphics;
//#endif

/** Vanilla text box with a hook to draw a themed frame behind the text. */
public abstract class NmEdit extends EditBox {
    protected NmEdit(Font f, int x, int y, int w, int h, String label) { super(f, x, y, w, h, Component.literal(label)); }

    protected abstract void frame(Gfx g, int mx, int my);

    private boolean digits;

    /** Only lets whole numbers (with an optional minus) be typed. */
    public void digitsOnly() { digits = true; setMaxLength(9); }

    @Override
    public void insertText(String s) { super.insertText(digits ? s.replaceAll("[^0-9-]", "") : s); }

    //#if MC >= 260100
    @Override
    public void extractWidgetRenderState(GuiGraphicsExtractor g, int mx, int my, float pt) {
        frame(new Gfx(g), mx, my);
        super.extractWidgetRenderState(g, mx, my, pt);
    }
    //#else
    @Override
    public void renderWidget(GuiGraphics g, int mx, int my, float pt) {
        frame(new Gfx(g), mx, my);
        super.renderWidget(g, mx, my, pt);
    }
    //#endif
}
