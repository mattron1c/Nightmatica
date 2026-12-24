package dev.nightmatica.gui;

import dev.nightmatica.compat.Gfx;
import dev.nightmatica.compat.NmEdit;
import dev.nightmatica.compat.NmWidget;
import dev.nightmatica.NmConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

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
            if (since < 450 && rippleRadius() > 0) {
                float t = since / 450f;
                // a flash in the widget's own shape: a clipped circle would poke out of the rounded corners
                Ui.round(g, getX(), getY(), width, height, this instanceof Button b ? b.radius : 6, Theme.alpha(0xFFFFFFFF, 0.18f * (1 - Ui.easeOutCubic(t))));
            }
            g.pop();
            Ui.alpha = old;
            if (tip != null && isHovered() && hover > 0.85f) g.tooltip(font(), font().split(Component.literal(tip), 220), mx, my);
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
        public int radius = 6;
        private float sel = -1;

        public Button(int x, int y, int w, int h, String label, Style style, Runnable action) {
            this(x, y, w, h, label, null, style, action);
        }

        public Button(int x, int y, int w, int h, String label, Supplier<String> dynamic, Style style, Runnable action) {
            super(x, y, w, h, label);
            this.action = action;
            this.style = style;
            this.dynamic = dynamic;
            if (style == Style.CHIP || style == Style.ICON) radius = h / 2;
        }

        @Override
        protected void draw(Gfx g, int mx, int my, float dt) {
            int x = getX(), y = getY(), w = width, h = height, r = radius;
            if (sel < 0) sel = selected ? 1 : 0;
            sel = Ui.approach(sel, selected ? 1f : 0f, 14f, dt);
            String label = dynamic != null ? dynamic.get() : getMessage().getString();
            Font f = font();
            float old = Ui.alpha;
            if (!active) Ui.alpha *= 0.4f;
            int text = Theme.TEXT;
            switch (style) {
                case PRIMARY -> {
                    Ui.shadow(g, x, y + 1, w, h, 4, Theme.alpha(Theme.ACCENT, 0.22f + 0.35f * hover));
                    Ui.roundGradient(g, x, y, w, h, r, Theme.brighten(Theme.ACCENT, 0.1f * hover), Theme.brighten(Theme.ACCENT2, 0.12f * hover));
                    Ui.rect(g, x + r, y + 1, w - 2 * r, 1, 0x30FFFFFF);
                }
                case DANGER -> Ui.card(g, x, y, w, h, r, Theme.lerp(0xFF2A1A24, 0xFF4A1E30, hover), Theme.lerp(0xFF5A2A3C, Theme.BAD, hover));
                case CHIP -> {
                    Ui.card(g, x, y, w, h, r, Theme.lerp(Theme.CARD, Theme.CARD_HI, hover), Theme.lerp(Theme.BORDER, Theme.BORDER_HI, hover));
                    if (sel > 0.01f) Ui.round(g, x, y, w, h, r, Theme.alpha(Theme.ACCENT, sel));
                    text = Theme.lerp(Theme.lerp(Theme.MUTED, Theme.TEXT, hover), 0xFFFFFFFF, sel);
                }
                case ICON -> {
                    float k = Math.max(hover, sel);
                    if (k > 0.01f) Ui.round(g, x, y, w, h, r, Theme.alpha(Theme.CARD_HI, k));
                    text = Theme.lerp(Theme.MUTED, selected ? Theme.ACCENT2 : Theme.TEXT, k);
                }
                case FLAT -> {
                    if (hover > 0.01f) Ui.round(g, x, y, w, h, r, Theme.alpha(Theme.CARD_HI, hover));
                    text = Theme.lerp(Theme.MUTED, Theme.TEXT, hover);
                }
                default -> Ui.card(g, x, y, w, h, r, Theme.lerp(Theme.CARD, Theme.CARD_HI, hover), Theme.lerp(Theme.BORDER, Theme.BORDER_HI, hover));
            }
            String s = Ui.clip(f, label, w - 6);
            Ui.text(g, f, s, x + (w - f.width(s)) / 2, y + (h - 8) / 2 + 1, text, style == Style.PRIMARY);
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
        private float knob;

        public Toggle(int x, int y, int w, int h, String label, BooleanSupplier get, Consumer<Boolean> set) {
            super(x, y, w, h, label);
            this.get = get;
            this.set = set;
            this.knob = get.getAsBoolean() ? 1 : 0;
        }

        @Override
        protected void draw(Gfx g, int mx, int my, float dt) {
            boolean on = get.getAsBoolean();
            knob = Ui.approach(knob, on ? 1 : 0, 14f, dt);
            float k = Ui.easeInOut(knob);
            int x = getX(), y = getY(), w = width, h = height;
            Ui.card(g, x, y, w, h, 6, Theme.lerp(Theme.CARD, Theme.CARD_HI, hover * 0.7f), Theme.lerp(Theme.BORDER, Theme.BORDER_HI, hover));
            Font f = font();
            Ui.text(g, f, Ui.clip(f, getMessage().getString(), w - 42), x + 8, y + (h - 8) / 2 + 1,
                    Theme.lerp(Theme.MUTED, Theme.TEXT, 0.55f + 0.45f * Math.max(k, hover)), false);
            int sw = 24, sh = 12, sx = x + w - sw - 7, sy = y + (h - sh) / 2;
            if (k > 0.02f) Ui.shadow(g, sx, sy, sw, sh, 3, Theme.alpha(Theme.ACCENT, 0.3f * k));
            Ui.round(g, sx, sy, sw, sh, 6, Theme.lerp(0xFF2E3446, Theme.ACCENT, k));
            int kx = sx + 6 + Math.round((sw - 12) * k);
            Ui.circle(g, kx, sy + 6, 5, 0xFFF5F7FF);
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
            Ui.card(g, x, y, w, h, 6, Theme.lerp(Theme.CARD, Theme.CARD_HI, hover * 0.7f), Theme.lerp(Theme.BORDER, Theme.BORDER_HI, hover));
            Font f = font();
            int i = Math.max(0, Math.min(options.length - 1, get.getAsInt()));
            if (lastIndex != -1 && lastIndex != i) slide = 1f;
            lastIndex = i;
            slide = Ui.approach(slide, 0, 14f, dt);
            String v = options[i];
            int vw = f.width(v);
            String label = getMessage().getString();
            if (!label.isEmpty()) Ui.text(g, f, Ui.clip(f, label, w - vw - 30), x + 8, y + (h - 8) / 2 + 1, Theme.MUTED, false);
            int vx = label.isEmpty() ? x + (w - vw) / 2 : x + w - vw - 16;
            float old = Ui.alpha;
            Ui.alpha *= 1 - slide;
            Ui.text(g, f, v, vx + (int) (slide * 8), y + (h - 8) / 2 + 1, Theme.ACCENT2, false);
            Ui.alpha = old;
            if (!label.isEmpty()) Ui.text(g, f, "›", x + w - 10, y + (h - 8) / 2 + 1, Theme.lerp(Theme.DIM, Theme.TEXT, hover), false);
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
        private float shown = -1;

        public Slider(int x, int y, int w, int h, String label, double min, double max, double step,
                      DoubleSupplier get, DoubleConsumer set, java.util.function.DoubleFunction<String> fmt) {
            super(x, y, w, h, label);
            this.min = min; this.max = max; this.step = step;
            this.get = get; this.set = set; this.fmt = fmt;
        }

        @Override
        protected void draw(Gfx g, int mx, int my, float dt) {
            int x = getX(), y = getY(), w = width, h = height;
            Ui.card(g, x, y, w, h, 6, Theme.lerp(Theme.CARD, Theme.CARD_HI, hover * 0.7f), Theme.lerp(Theme.BORDER, Theme.BORDER_HI, hover));
            Font f = font();
            double v = get.getAsDouble();
            float frac = (float) ((v - min) / (max - min));
            if (shown < 0) shown = frac;
            shown = Ui.approach(shown, frac, 18f, dt);
            String val = fmt.apply(v);
            Ui.text(g, f, Ui.clip(f, getMessage().getString(), w - f.width(val) - 20), x + 8, y + 4, Theme.MUTED, false);
            Ui.text(g, f, val, x + w - 8 - f.width(val), y + 4, Theme.ACCENT2, false);
            int tx = x + 8, tw = w - 16, ty = y + h - 6;
            Ui.round(g, tx, ty - 1, tw, 3, 1, 0xFF2E3446);
            int fw = Math.round(tw * shown);
            if (fw > 2) Ui.roundGradient(g, tx, ty - 1, fw, 3, 1, Theme.ACCENT, Theme.ACCENT2);
            int kx = tx + fw;
            if (hover > 0.05f) Ui.glow(g, kx, ty, 18, Theme.alpha(Theme.ACCENT2, 0.5f * hover));
            Ui.circle(g, kx, ty, 3 + Math.round(hover), 0xFFF5F7FF);
        }

        @Override protected int rippleRadius() { return 0; }

        private void setFrom(double mouseX) {
            double frac = (mouseX - getX() - 8) / (width - 16.0);
            frac = Math.max(0, Math.min(1, frac));
            double v = min + (max - min) * frac;
            v = Math.round(v / step) * step;
            set.accept(Math.max(min, Math.min(max, v)));
        }

        @Override
        protected void pressed(double mx, double my, int button) { setFrom(mx); }

        @Override
        protected void dragged(double mx, double my) { setFrom(mx); }

        @Override
        protected void released() { NmConfig.save(); }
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
            setTextColor(Theme.TEXT);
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
            if (focusAnim > 0.02f) Ui.shadow(g, bx, by, bw, bh, 4, Theme.alpha(Theme.ACCENT, 0.32f * focusAnim));
            Ui.card(g, bx, by, bw, bh, 7, Theme.FIELD, Theme.lerp(hov ? Theme.BORDER_HI : Theme.BORDER, Theme.ACCENT, focusAnim));
            if (icon != null) Ui.text(g, font(), icon, bx + 8, getY(), Theme.lerp(Theme.DIM, Theme.ACCENT2, focusAnim), false);
            if (getValue().isEmpty() && !focus) Ui.text(g, font(), label, getX(), getY(), Theme.DIM, false);
        }

        @Override
        public boolean isMouseOver(double mx, double my) {
            int bx = boxX(), by = boxY();
            return visible && mx >= bx && mx < bx + bw && my >= by && my < by + bh;
        }
    }
}
