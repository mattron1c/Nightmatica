package dev.nightmatica.compat;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.Component;
//#if MC >= 260100
import net.minecraft.client.gui.GuiGraphicsExtractor;
//#else
import net.minecraft.client.gui.GuiGraphics;
//#endif
//#if MC >= 12109
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
//#endif

/** Widget base class with the same hooks on every version. */
public abstract class NmWidget extends AbstractWidget {
    private int button;

    protected NmWidget(int x, int y, int w, int h, String label) { super(x, y, w, h, Component.literal(label)); }

    protected abstract void paint(Gfx g, int mx, int my);
    protected abstract void pressed(double x, double y, int button);
    protected void dragged(double x, double y) {}
    protected void released() {}
    protected boolean rightClickable() { return false; }

    private boolean accepts(int b) {
        button = b;
        return b == 0 || b == 1 && rightClickable();
    }

    @Override protected void updateWidgetNarration(NarrationElementOutput out) { defaultButtonNarrationText(out); }

    //#if MC >= 260100
    @Override protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mx, int my, float pt) { paint(new Gfx(g), mx, my); }
    //#else
    @Override protected void renderWidget(GuiGraphics g, int mx, int my, float pt) { paint(new Gfx(g), mx, my); }
    //#endif

    //#if MC >= 12109
    @Override public void onClick(MouseButtonEvent e, boolean dbl) { pressed(e.x(), e.y(), MC.button(e.button())); }
    @Override protected void onDrag(MouseButtonEvent e, double dx, double dy) { dragged(e.x(), e.y()); }
    @Override public void onRelease(MouseButtonEvent e) { released(); }
    @Override protected boolean isValidClickButton(MouseButtonInfo i) { return accepts(MC.button(i.button())); }
    //#else
    @Override public void onClick(double x, double y) { pressed(x, y, button); }
    @Override protected void onDrag(double x, double y, double dx, double dy) { dragged(x, y); }
    @Override public void onRelease(double x, double y) { released(); }
    @Override protected boolean isValidClickButton(int b) { return accepts(b); }
    //#endif
}
