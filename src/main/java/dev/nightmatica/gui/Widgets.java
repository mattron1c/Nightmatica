package dev.nightmatica.gui;

import dev.nightmatica.compat.Gfx;
import dev.nightmatica.compat.NmEdit;
import dev.nightmatica.compat.NmWidget;
import dev.nightmatica.NmConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/** Custom-drawn, animated widgets for the Nightmatica menu. */
public final class Widgets {
    private Widgets() {}

    static Font font() { return Minecraft.getInstance().font; }

    static void clickSound() {
        if (!NmConfig.get().uiSounds) return;
        Minecraft.getInstance().getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK.value(), 1.6f, 0.18f));
    }

    public abstract static class Base extends NmWidget {
        protected float hover, press;
        protected String tip;
        private long last = System.nanoTime();
        private long rippleAt;
        private int rippleX, rippleY;
        /** Entrance animation start (ms) - set by the screen for staggered fade-ins. */
        public long appearAt = System.currentTimeMillis();

        Base(int x, int y, int w, int h, String label) {
            super(x, y, w, h, label);
        }

        public Base tip(String t) { this.tip = t; return this; }

        protected float dt() {
            long now = System.nanoTime();
            float d = Math.min(0.1f, (now - last) / 1e9f);
            last = now;
            return d;
        }

        @Override
        protected void paint(Gfx g, int mx, int my) {
            float d = dt();
            hover = Ui.approach(hover, isHovered() && active ? 1f : 0f, 16f, d);
            press = Ui.approach(press, 0f, 10f, d);
            float appear = Anim.enabled() ? Ui.easeOutCubic((System.currentTimeMillis() - appearAt) / (260f / Anim.speed())) : 1f;
            float old = Ui.alpha;
            Ui.alpha *= appear;
            g.push();
            g.translate(0, (1 - appear) * 6);
            draw(g, mx, my, d);
            long since = System.currentTimeMillis() - rippleAt;
            if (since < 450 && !(this instanceof Button) && rippleRadius() > 0) {
                float t = since / 450f;
                // a flash in the widget's own shape: a clipped circle would poke out of the rounded corners
                Ui.round(g, getX(), getY(), width, height, height / 2, Theme.alpha(0xFFFFFFFF, 0.18f * (1 - Ui.easeOutCubic(t))));
            }
            g.pop();
            Ui.alpha = old;
            if (tip != null && isHovered() && hover > 0.85f) NightScreen.tip = tip;
        }

        protected int rippleRadius() { return Math.max(width, height); }

        protected abstract void draw(Gfx g, int mx, int my, float dt);

        protected void click(double mx, double my) {
            clickSound();
            press = 1f;
            rippleAt = System.currentTimeMillis();
            rippleX = (int) mx;
            rippleY = (int) my;
        }
    }

    public enum Style { PRIMARY, GHOST, DANGER, CHIP, ICON, FLAT }

    public static class Button extends Base {
        private final Runnable action;
        private final Style style;
        private final Supplier<String> dynamic;
        public boolean selected;
        private float sel = -1;

        public Button(int x, int y, int w, int h, String label, Style style, Runnable action) {
            this(x, y, w, h, label, null, style, action);
        }

        public Button(int x, int y, int w, int h, String label, Supplier<String> dynamic, Style style, Runnable action) {
            super(x, y, w, h, label);
            this.action = action;
            this.style = style;
            this.dynamic = dynamic;
        }

        @Override
        protected void draw(Gfx g, int mx, int my, float dt) {
            if (sel < 0) sel = selected ? 1 : 0;
            sel = Ui.approach(sel, selected ? 1f : 0f, 14f, dt);
            float old = Ui.alpha;
            if (!active) Ui.alpha *= 0.4f;
            Ui.button(g, getX(), getY(), width, height, dynamic != null ? dynamic.get() : getMessage().getString(), style, hover, press, sel);
            Ui.alpha = old;
        }

        @Override
        protected void pressed(double mx, double my, int button) {
            click(mx, my);
            action.run();
        }
    }

    public static class Toggle extends Base {
        private final BooleanSupplier get;
        private final Consumer<Boolean> set;
        private float knob, speed;

        public Toggle(int x, int y, int w, int h, String label, BooleanSupplier get, Consumer<Boolean> set) {
            super(x, y, w, h, label);
            this.get = get;
            this.set = set;
            this.knob = get.getAsBoolean() ? 1 : 0;
        }

        @Override
        protected void draw(Gfx g, int mx, int my, float dt) {
            boolean on = get.getAsBoolean();
            // a spring: overshoots a little and settles
            if (Anim.enabled()) for (int i = 0; i < 4; i++) {
                float s = Math.min(0.05f, dt) / 4;
                speed += (((on ? 1 : 0) - knob) * 340 - speed * 25) * s;
                knob += speed * s;
            } else { knob = on ? 1 : 0; speed = 0; }
            float k = Math.max(0, Math.min(1, knob));
            int x = getX(), y = getY(), w = width, h = height;
            Ui.card(g, x, y, w, h, h / 2, Theme.lerp(Theme.CARD, Theme.CARD_HI, hover * 0.6f), Theme.BORDER);
            Font f = font();
            Ui.text(g, f, Ui.clip(f, getMessage().getString(), w - 50), x + 11, y + (h - 8) / 2 + 1,
                    Theme.lerp(Theme.MUTED, Theme.TEXT, 0.55f + 0.45f * Math.max(k, hover)), false);
            int sw = 26, sh = 12;
            float sx = x + w - sw - 6, sy = y + (h - sh) / 2f, a = Math.max(0, Math.min(1, knob));
            Ui.pane(sx, sy, sw, sh, sh / 2f).tint(Theme.lerp(0x30FFFFFF, Theme.alpha(Theme.ACCENT, 0.9f), a)).shadow(0).bend(0.4f);
            // the knob stretches while it moves, like a drop
            float st = Math.min(6, Math.abs(speed) * 0.55f) + hover;
            Ui.pane(sx + 1 + a * (sw - 12) - st / 2, sy + 1, 10 + st, sh - 2, sh / 2f - 1).tint(0xDCFFFFFF).shadow(0.4f).bend(0.5f);
        }

        @Override protected int rippleRadius() { return 0; }

        @Override
        protected void pressed(double mx, double my, int button) {
            click(mx, my);
            set.accept(!get.getAsBoolean());
        }
    }

    public static class Cycle extends Base {
        private final String[] options;
        private final IntSupplier get;
        private final IntConsumer set;
        private float slide;
        private int lastIndex = -1;

        public Cycle(int x, int y, int w, int h, String label, String[] options, IntSupplier get, IntConsumer set) {
            super(x, y, w, h, label);
            this.options = options;
            this.get = get;
            this.set = set;
        }

        @Override
        protected void draw(Gfx g, int mx, int my, float dt) {
            int x = getX(), y = getY(), w = width, h = height;
            Ui.card(g, x, y, w, h, h / 2, Theme.lerp(Theme.CARD, Theme.CARD_HI, hover * 0.6f), Theme.BORDER);
            Font f = font();
            int i = Math.max(0, Math.min(options.length - 1, get.getAsInt()));
            if (lastIndex != -1 && lastIndex != i) slide = 1f;
            lastIndex = i;
            slide = Ui.approach(slide, 0, 14f, dt);
            String v = options[i];
            int vw = Ui.w(v);
            String label = getMessage().getString();
            if (!label.isEmpty()) Ui.text(g, f, Ui.clip(f, label, w - vw - 36), x + 11, y + (h - 8) / 2 + 1, Theme.MUTED, false);
            int vx = label.isEmpty() ? x + (w - vw) / 2 : x + w - vw - 19;
            float old = Ui.alpha;
            Ui.alpha *= 1 - slide;
            Ui.text(g, f, v, vx + (int) (slide * 8), y + (h - 8) / 2 + 1, Theme.ACCENT2, false);
            Ui.alpha = old;
            if (!label.isEmpty()) Ui.text(g, f, "›", x + w - 16, y + (h - 8) / 2 + 1, Theme.lerp(Theme.DIM, Theme.TEXT, hover), false);
        }

        @Override
        protected void pressed(double mx, double my, int button) {
            click(mx, my);
            int n = options.length;
            boolean back = button == 1;
            set.accept((get.getAsInt() + (back ? n - 1 : 1)) % n);
        }

        @Override protected boolean rightClickable() { return true; }
    }

    public static class Slider extends Base {
        private final double min, max, step;
        private final DoubleSupplier get;
        private final DoubleConsumer set;
        private final java.util.function.DoubleFunction<String> fmt;
        private float shown = -1, grab;
        private boolean held;

        public Slider(int x, int y, int w, int h, String label, double min, double max, double step,
                      DoubleSupplier get, DoubleConsumer set, java.util.function.DoubleFunction<String> fmt) {
            super(x, y, w, h, label);
            this.min = min; this.max = max; this.step = step;
            this.get = get; this.set = set; this.fmt = fmt;
        }

        @Override
        protected void draw(Gfx g, int mx, int my, float dt) {
            int x = getX(), y = getY(), w = width, h = height;
            Ui.card(g, x, y, w, h, h / 2, Theme.lerp(Theme.CARD, Theme.CARD_HI, hover * 0.6f), Theme.BORDER);
            Font f = font();
            double v = get.getAsDouble();
            float frac = (float) ((v - min) / (max - min));
            if (shown < 0) shown = frac;
            shown = Ui.approach(shown, frac, 18f, dt);
            String val = fmt.apply(v);
            Ui.text(g, f, Ui.clip(f, getMessage().getString(), w - Ui.w(val) - 26), x + 11, y + 3, Theme.MUTED, false);
            Ui.text(g, f, val, x + w - 11 - Ui.w(val), y + 3, Theme.ACCENT2, false);
            int tx = x + 11, tw = w - 22;
            float ty = y + h - 6.5f, fw = tw * shown;
            Ui.pane(tx, ty - 1.5f, tw, 3, 1.5f).tint(0x60000000).shadow(0).bend(0.2f);
            Ui.pane(tx, ty - 1.5f, Math.max(3, fw), 3, 1.5f).tint(Theme.alpha(Theme.ACCENT2, 0.95f)).shadow(0).bend(0.2f);
            grab = Ui.approach(grab, held ? 1 : 0, 14f, dt);
            float s = 4 + hover * 0.8f + grab * 1.4f;
            Ui.pane(tx + fw - s * 1.3f, ty - s, s * 2.6f, s * 2, s).tint(Theme.lerp(0xE8FFFFFF, 0x60FFFFFF, grab)).shadow(0.5f).bend(0.8f);
        }

        @Override protected int rippleRadius() { return 0; }

        private void setFrom(double mouseX) {
            double frac = (mouseX - getX() - 11) / (width - 22.0);
            frac = Math.max(0, Math.min(1, frac));
            double v = min + (max - min) * frac;
            v = Math.round(v / step) * step;
            set.accept(Math.max(min, Math.min(max, v)));
        }

        @Override
        protected void pressed(double mx, double my, int button) { held = true; setFrom(mx); }

        @Override
        protected void dragged(double mx, double my) { setFrom(mx); }

        @Override
        protected void released() { held = false; NmConfig.save(); }
    }

    /** Vanilla text box (selection, clipboard and IME all work) wearing the theme. */
    public static class Field extends NmEdit {
        private final String label;
        private float focusAnim;
        private long last = System.nanoTime();
        public final String icon;
        private final int padL, padT, bw, bh;

        public Field(int x, int y, int w, int h, String label, String value, Consumer<String> onChange) {
            this(x, y, w, h, label, value, null, onChange);
        }

        public Field(int x, int y, int w, int h, String label, String value, String icon, Consumer<String> onChange) {
            super(font(), x + (icon != null ? 20 : 8), y + (h - 8) / 2 + 1, w - (icon != null ? 28 : 16), 10, label);
            this.label = label;
            this.icon = icon;
            this.padL = icon != null ? 20 : 8;
            this.padT = (h - 8) / 2 + 1;
            this.bw = w; this.bh = h;
            setBordered(false);
            setMaxLength(160);
            setValue(value);
            setResponder(onChange);
        }

        /** Box (outer) position; moves with setX / setY. */
        public int boxX() { return getX() - padL; }
        public int boxY() { return getY() - padT; }

        /** Places the outer box at (x, y). */
        public void moveBox(int x, int y) { setX(x + padL); setY(y + padT); }

        @Override
        protected void frame(Gfx g, int mx, int my) {
            int bx = boxX(), by = boxY();
            long now = System.nanoTime();
            float dt = Math.min(0.1f, (now - last) / 1e9f);
            last = now;
            boolean focus = isFocused();
            focusAnim = Ui.approach(focusAnim, focus ? 1 : 0, 14f, dt);
            boolean hov = mx >= bx && mx < bx + bw && my >= by && my < by + bh;
            Ui.pane(bx, by, bw, bh, Math.min(bh / 2f, 12)).tint(Theme.lerp(Theme.FIELD, 0x60000010, focusAnim)).edge(Theme.alpha(Theme.ACCENT2, focusAnim * 0.9f))
                    .glow(hov ? 0.05f : 0).shadow(0.15f);
            int ty = by + padT - 1;
            if (icon != null) Ui.text(g, font(), icon, bx + 8, ty, Theme.lerp(Theme.DIM, Theme.ACCENT2, focusAnim), false);
            String v = getValue();
            int x0 = bx + padL, room = bw - padL - 8, cur = Math.min(getCursorPosition(), v.length());
            if (v.isEmpty()) {
                Ui.text(g, font(), Ui.clip(font(), label, room - 4), x0 + (focus ? 4 : 0), ty, Theme.DIM, false);
                if (!focus) return;
            }
            // keep the caret in view
            from = Math.min(from, Math.min(cur, v.length()));
            while (from < cur && Ui.w(v.substring(from, cur)) > room - 2) from++;
            while (from > 0 && Ui.w(v.substring(from - 1)) <= room - 2) from--;
            int to = v.length();
            while (to > from && Ui.w(v.substring(from, to)) > room) to--;
            String h = getHighlighted();
            if (focus && !h.isEmpty()) {
                int a = v.startsWith(h, cur) ? cur : Math.max(0, cur - h.length()), b = a + h.length();
                a = Math.max(from, a); b = Math.min(to, b);
                if (b > a) Ui.rect(g, x0 + Ui.w(v.substring(from, a)), ty - 1, Ui.w(v.substring(a, b)) + 1, 10, Theme.alpha(Theme.ACCENT, 0.75f));
            }
            Ui.text(g, font(), v.substring(from, to), x0, ty, Theme.TEXT, false);
            if (focus && (System.currentTimeMillis() / 500 & 1) == 0) Ui.rect(g, x0 + Ui.w(v.substring(from, Math.max(from, cur))), ty - 1, 1, 10, Theme.TEXT);
        }

        private int from;

        /** Puts the caret where the mouse is. Minecraft would measure with its own, narrower letters. */
        public void caret(double mx, boolean select) {
            String v = getValue();
            int i = from;
            double x = mx - boxX() - padL;
            while (i < v.length() && (Ui.w(v.substring(from, i)) + Ui.w(v.substring(from, i + 1))) / 2.0 < x) i++;
            moveCursorTo(i, select);
        }

        @Override
        public boolean isMouseOver(double mx, double my) {
            int bx = boxX(), by = boxY();
            return visible && mx >= bx && mx < bx + bw && my >= by && my < by + bh;
        }
    }
}
