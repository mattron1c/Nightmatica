package dev.nightmatica.compat;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
//#if MC >= 260100
import net.minecraft.client.gui.GuiGraphicsExtractor;
//#else
import net.minecraft.client.gui.GuiGraphics;
//#endif
//#if MC >= 12109
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
//#endif

import java.util.ArrayList;
import java.util.List;

/** Screen base class: subclasses see one drawing and input API on every version. */
public abstract class NmScreen extends Screen {
    //#if MC >= 12109
    protected static final int MOD_SHIFT = com.mojang.blaze3d.platform.InputConstants.MOD_SHIFT;
    //#else
    protected static final int MOD_SHIFT = 1;
    //#endif

    private final List<AbstractWidget> content = new ArrayList<>();

    protected NmScreen(String title) { super(Component.literal(title)); }

    protected abstract void drawBack(Gfx g, int mx, int my, float pt);
    protected abstract void drawScreen(Gfx g, int mx, int my, float pt);

    /** @return true when the event was used */
    protected abstract boolean mouseDown(double x, double y, int button, boolean dbl);
    protected abstract boolean mouseDrag(double x, double y, int button, double dx, double dy);
    protected abstract boolean mouseUp(double x, double y, int button);
    protected abstract boolean keyDown(int key, int scan, int mods);
    protected abstract boolean typed(int codepoint, int mods);

    protected void clearContent() { content.clear(); }

    /** A widget drawn by {@link #drawContent}. */
    protected <T extends AbstractWidget> T addContent(T w) {
        addWidget(w);
        content.add(w);
        return w;
    }

    protected void drawContent(Gfx g, int mx, int my, float pt) {
        for (AbstractWidget w : content) drawWidget(w, g, mx, my, pt);
    }

    public static void drawWidget(AbstractWidget w, Gfx g, int mx, int my, float pt) {
        //#if MC >= 260100
        w.extractRenderState(g.raw, mx, my, pt);
        //#else
        w.render(g.raw, mx, my, pt);
        //#endif
    }

    protected void blur(Gfx g, float pt) {
        //#if MC >= 12106
        g.raw.blurBeforeThisStratum();
        //#elseif MC >= 12102
        renderBlurredBackground();
        //#else
        renderBlurredBackground(pt);
        //#endif
    }

    //#if MC >= 260100
    @Override public void extractBackground(GuiGraphicsExtractor g, int mx, int my, float pt) { drawBack(new Gfx(g), mx, my, pt); }
    @Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float pt) { drawScreen(new Gfx(g), mx, my, pt); }
    //#elseif MC >= 12106
    @Override public void renderBackground(GuiGraphics g, int mx, int my, float pt) { drawBack(new Gfx(g), mx, my, pt); }
    @Override public void render(GuiGraphics g, int mx, int my, float pt) { drawScreen(new Gfx(g), mx, my, pt); }
    //#else
    @Override public void renderBackground(GuiGraphics g, int mx, int my, float pt) {}
    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        Gfx x = new Gfx(g);
        drawBack(x, mx, my, pt);
        drawScreen(x, mx, my, pt);
    }
    //#endif

    // ---- input ----

    //#if MC >= 12109
    private static MouseButtonEvent ev(double x, double y, int b) { return new MouseButtonEvent(x, y, new MouseButtonInfo(MC.rawButton(b), 0)); }

    @Override public boolean mouseClicked(MouseButtonEvent e, boolean dbl) { return mouseDown(e.x(), e.y(), MC.button(e.button()), dbl); }
    @Override public boolean mouseDragged(MouseButtonEvent e, double dx, double dy) { return mouseDrag(e.x(), e.y(), MC.button(e.button()), dx, dy); }
    @Override public boolean mouseReleased(MouseButtonEvent e) { return mouseUp(e.x(), e.y(), MC.button(e.button())); }
    @Override public boolean keyPressed(KeyEvent e) { return keyDown(e.key(), SCAN(e), e.modifiers()); }

    private static int SCAN(KeyEvent e) {
        //#if MC >= 260300
        return e.keycode();
        //#else
        return e.scancode();
        //#endif
    }

    protected boolean baseMouseDown(double x, double y, int b) { return super.mouseClicked(ev(x, y, b), false); }
    protected boolean baseMouseDrag(double x, double y, int b, double dx, double dy) { return super.mouseDragged(ev(x, y, b), dx, dy); }
    protected boolean baseMouseUp(double x, double y, int b) { return super.mouseReleased(ev(x, y, b)); }
    protected boolean baseKeyDown(int k, int s, int m) { return super.keyPressed(new KeyEvent(k, s, m)); }

    protected static boolean click(GuiEventListener w, double x, double y, int b) { return w.mouseClicked(ev(x, y, b), false); }
    protected static boolean key(GuiEventListener w, int k, int s, int m) { return w.keyPressed(new KeyEvent(k, s, m)); }
    //#if MC >= 260100
    @Override public boolean charTyped(CharacterEvent e) { return typed(e.codepoint(), 0); }
    protected boolean baseTyped(int cp, int m) { return super.charTyped(new CharacterEvent(cp)); }
    protected static boolean chr(GuiEventListener w, int cp, int m) { return w.charTyped(new CharacterEvent(cp)); }
    //#else
    @Override public boolean charTyped(CharacterEvent e) { return typed(e.codepoint(), e.modifiers()); }
    protected boolean baseTyped(int cp, int m) { return super.charTyped(new CharacterEvent(cp, m)); }
    protected static boolean chr(GuiEventListener w, int cp, int m) { return w.charTyped(new CharacterEvent(cp, m)); }
    //#endif
    //#else
    private long lastDown;
    @Override
    public boolean mouseClicked(double x, double y, int b) {
        long now = System.currentTimeMillis();
        boolean dbl = now - lastDown < 250;
        lastDown = now;
        return mouseDown(x, y, b, dbl);
    }
    @Override public boolean mouseDragged(double x, double y, int b, double dx, double dy) { return mouseDrag(x, y, b, dx, dy); }
    @Override public boolean mouseReleased(double x, double y, int b) { return mouseUp(x, y, b); }
    @Override public boolean keyPressed(int k, int s, int m) { return keyDown(k, s, m); }
    @Override public boolean charTyped(char c, int m) { return typed(c, m); }

    protected boolean baseMouseDown(double x, double y, int b) { return super.mouseClicked(x, y, b); }
    protected boolean baseMouseDrag(double x, double y, int b, double dx, double dy) { return super.mouseDragged(x, y, b, dx, dy); }
    protected boolean baseMouseUp(double x, double y, int b) { return super.mouseReleased(x, y, b); }
    protected boolean baseKeyDown(int k, int s, int m) { return super.keyPressed(k, s, m); }
    protected boolean baseTyped(int cp, int m) { return super.charTyped((char) cp, m); }

    protected static boolean click(GuiEventListener w, double x, double y, int b) { return w.mouseClicked(x, y, b); }
    protected static boolean key(GuiEventListener w, int k, int s, int m) { return w.keyPressed(k, s, m); }
    protected static boolean chr(GuiEventListener w, int cp, int m) { return w.charTyped((char) cp, m); }
    //#endif
}
