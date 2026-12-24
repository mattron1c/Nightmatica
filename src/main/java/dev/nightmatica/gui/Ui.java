package dev.nightmatica.gui;

import dev.nightmatica.compat.Gfx;
import dev.nightmatica.compat.MC;
import dev.nightmatica.compat.Tex;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.resources.Identifier;

import java.util.HashMap;
import java.util.Map;

/**
 * Drawing helpers. Rounded corners, circles and glows are drawn with small textures generated at the
 * screen's real pixel density, so curves are anti-aliased instead of stepping in GUI pixels.
 */
public final class Ui {
    private Ui() {}

    /** Global opacity multiplier (page transitions, open / close fades). */
    public static float alpha = 1f;

    static int a(int c) {
        if (alpha >= 0.999f) return c;
        return Theme.alpha(c, alpha);
    }

    // ------------------------------------------------------------------ textures

    private static final Map<Long, Identifier> SHAPES = new HashMap<>();
    private static Identifier glowTex;
    private static int texCounter;

    static int scale() {
        double s = Minecraft.getInstance().getWindow().getGuiScale();
        return Math.max(1, Math.min(8, (int) Math.ceil(s)));
    }

    /** kind 0 = disk, 1 = 1px ring. Texture is 2R x 2R texels, R = r * scale. */
    private static Identifier shape(int kind, int r, int s) {
        long key = ((long) kind << 40) | ((long) r << 16) | s;
        Identifier id = SHAPES.get(key);
        if (id != null) return id;
        int R = Math.min(512, r * s);
        int size = R * 2;
        NativeImage img = new NativeImage(size, size, true);
        double ringIn = R - s;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                // 4x4 supersampling for a clean edge
                int hit = 0;
                for (int sy = 0; sy < 4; sy++) for (int sx = 0; sx < 4; sx++) {
                    double px = x + (sx + 0.5) / 4 - R, py = y + (sy + 0.5) / 4 - R;
                    double d = Math.sqrt(px * px + py * py);
                    if (d <= R && (kind == 0 || d >= ringIn)) hit++;
                }
                int al = hit * 255 / 16;
                Tex.pixel(img, x, y, (al << 24) | 0xFFFFFF);
            }
        }
        id = MC.id("ui/shape_" + (texCounter++));
        Tex.register(id, "nightmatica shape", img, true);
        SHAPES.put(key, id);
        return id;
    }

    static Identifier glow() {
        if (glowTex != null) return glowTex;
        int n = 64;
        NativeImage img = new NativeImage(n, n, true);
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
            double dx = (x + 0.5 - n / 2.0) / (n / 2.0), dy = (y + 0.5 - n / 2.0) / (n / 2.0);
            double d = Math.sqrt(dx * dx + dy * dy);
            double v = d >= 1 ? 0 : Math.pow(1 - d, 2.2) * (1 - d * d);
            int al = (int) Math.round(Math.min(1, v * 1.15) * 255);
            Tex.pixel(img, x, y, (al << 24) | 0xFFFFFF);
        }
        glowTex = MC.id("ui/glow");
        Tex.register(glowTex, "nightmatica glow", img, true);
        return glowTex;
    }

    /** Forget generated textures (GUI scale changed or resources reloaded). */
    public static void resetTextures() {
        var tm = Minecraft.getInstance().getTextureManager();
        for (Identifier id : SHAPES.values()) tm.release(id);
        SHAPES.clear();
        if (glowTex != null) tm.release(glowTex);
        glowTex = null;
        if (shineTex != null) tm.release(shineTex);
        shineTex = null;
    }

    private static void corner(Gfx g, Identifier id, int x, int y, int r, int R, int qx, int qy, int c) {
        g.blit(id, x, y, qx * R, qy * R, r, r, R, R, R * 2, R * 2, c);
    }

    // ------------------------------------------------------------------ primitives

    public static void rect(Gfx g, int x, int y, int w, int h, int c) {
        c = a(c);
        if (w > 0 && h > 0 && (c >>> 24) != 0) g.fill(x, y, x + w, y + h, c);
    }

    /** Anti-aliased rounded rectangle. */
    public static void round(Gfx g, int x, int y, int w, int h, int r, int c) {
        c = a(c);
        if (w <= 0 || h <= 0 || (c >>> 24) == 0) return;
        r = Math.min(r, Math.min(w, h) / 2);
        if (r <= 0) { g.fill(x, y, x + w, y + h, c); return; }
        int s = scale();
        Identifier id = shape(0, r, s);
        int R = Math.min(512, r * s);
        g.fill(x, y + r, x + w, y + h - r, c);
        g.fill(x + r, y, x + w - r, y + r, c);
        g.fill(x + r, y + h - r, x + w - r, y + h, c);
        corner(g, id, x, y, r, R, 0, 0, c);
        corner(g, id, x + w - r, y, r, R, 1, 0, c);
        corner(g, id, x, y + h - r, r, R, 0, 1, c);
        corner(g, id, x + w - r, y + h - r, r, R, 1, 1, c);
    }

    /** Rounded rectangle whose colour runs left (c1) to right (c2). */
    public static void roundGradient(Gfx g, int x, int y, int w, int h, int r, int c1, int c2) {
        if (w <= 0 || h <= 0) return;
        r = Math.min(r, Math.min(w, h) / 2);
        if (r <= 0) { hGradient(g, x, y, w, h, c1, c2); return; }
        int s = scale();
        Identifier id = shape(0, r, s);
        int R = Math.min(512, r * s);
        int l = a(c1), rr = a(c2);
        // the caps are one flat colour each, so the gradient starts and ends exactly on them: no seams
        g.fill(x, y + r, x + r, y + h - r, l);
        g.fill(x + w - r, y + r, x + w, y + h - r, rr);
        hGradient(g, x + r, y, w - 2 * r, h, c1, c2);
        corner(g, id, x, y, r, R, 0, 0, l);
        corner(g, id, x + w - r, y, r, R, 1, 0, rr);
        corner(g, id, x, y + h - r, r, R, 0, 1, l);
        corner(g, id, x + w - r, y + h - r, r, R, 1, 1, rr);
    }

    /** 1 GUI-pixel anti-aliased rounded outline. */
    public static void roundOutline(Gfx g, int x, int y, int w, int h, int r, int c) {
        c = a(c);
        if (w <= 1 || h <= 1 || (c >>> 24) == 0) return;
        r = Math.min(r, Math.min(w, h) / 2);
        if (r <= 1) {
            g.fill(x, y, x + w, y + 1, c); g.fill(x, y + h - 1, x + w, y + h, c);
            g.fill(x, y + 1, x + 1, y + h - 1, c); g.fill(x + w - 1, y + 1, x + w, y + h - 1, c);
            return;
        }
        int s = scale();
        Identifier id = shape(1, r, s);
        int R = Math.min(512, r * s);
        g.fill(x + r, y, x + w - r, y + 1, c);
        g.fill(x + r, y + h - 1, x + w - r, y + h, c);
        g.fill(x, y + r, x + 1, y + h - r, c);
        g.fill(x + w - 1, y + r, x + w, y + h - r, c);
        corner(g, id, x, y, r, R, 0, 0, c);
        corner(g, id, x + w - r, y, r, R, 1, 0, c);
        corner(g, id, x, y + h - r, r, R, 0, 1, c);
        corner(g, id, x + w - r, y + h - r, r, R, 1, 1, c);
    }

    public static void circle(Gfx g, int cx, int cy, int r, int c) {
        c = a(c);
        if (r <= 0 || (c >>> 24) == 0) return;
        int s = scale();
        Identifier id = shape(0, r, s);
        int R = Math.min(512, r * s);
        g.blit(id, cx - r, cy - r, 0, 0, r * 2, r * 2, R * 2, R * 2, R * 2, R * 2, c);
    }

    public static void ring(Gfx g, int cx, int cy, int r, int c) {
        c = a(c);
        if (r <= 1 || (c >>> 24) == 0) return;
        int s = scale();
        Identifier id = shape(1, r, s);
        int R = Math.min(512, r * s);
        g.blit(id, cx - r, cy - r, 0, 0, r * 2, r * 2, R * 2, R * 2, R * 2, R * 2, c);
    }

    /** Soft round glow, centred, d = diameter. */
    public static void glow(Gfx g, int cx, int cy, int d, int c) {
        c = a(c);
        if (d <= 0 || (c >>> 24) == 0) return;
        g.blit(glow(), cx - d / 2, cy - d / 2, 0, 0, d, d, 64, 64, 64, 64, c);
    }

    /** Soft shadow / glow around a rectangle (nine-slice of the glow texture). */
    public static void shadow(Gfx g, int x, int y, int w, int h, int spread, int c) {
        c = a(c);
        if (spread <= 0 || (c >>> 24) == 0) return;
        Identifier id = glow();
        int X = x - spread, Y = y - spread, W = w + spread * 2, H = h + spread * 2;
        int k = Math.min(spread * 2, Math.min(W, H) / 2);
        g.blit(id, X, Y, 0, 0, k, k, 32, 32, 64, 64, c);
        g.blit(id, X + W - k, Y, 32, 0, k, k, 32, 32, 64, 64, c);
        g.blit(id, X, Y + H - k, 0, 32, k, k, 32, 32, 64, 64, c);
        g.blit(id, X + W - k, Y + H - k, 32, 32, k, k, 32, 32, 64, 64, c);
        if (W - 2 * k > 0) {
            g.blit(id, X + k, Y, 31.5f, 0, W - 2 * k, k, 1, 32, 64, 64, c);
            g.blit(id, X + k, Y + H - k, 31.5f, 32, W - 2 * k, k, 1, 32, 64, 64, c);
        }
        if (H - 2 * k > 0) {
            g.blit(id, X, Y + k, 0, 31.5f, k, H - 2 * k, 32, 1, 64, 64, c);
            g.blit(id, X + W - k, Y + k, 32, 31.5f, k, H - 2 * k, 32, 1, 64, 64, c);
        }
        if (W - 2 * k > 0 && H - 2 * k > 0) g.fill(X + k, Y + k, X + W - k, Y + H - k, c);
    }

    // ------------------------------------------------------------------ composites

    /** Glass panel with a soft drop shadow. {@code a} fades it. */
    public static void panel(Gfx g, int x, int y, int w, int h, float fade) {
        float old = alpha;
        alpha *= fade;
        shadow(g, x, y + 2, w, h, 8, 0x55000000);
        round(g, x, y, w, h, 7, Theme.PANEL);
        roundOutline(g, x, y, w, h, 7, Theme.PANEL_EDGE);
        alpha = old;
    }

    public static void card(Gfx g, int x, int y, int w, int h, int fill, int edge) {
        card(g, x, y, w, h, 6, fill, edge);
    }

    public static void card(Gfx g, int x, int y, int w, int h, int r, int fill, int edge) {
        round(g, x, y, w, h, r, fill);
        roundOutline(g, x, y, w, h, r, edge);
        // light catching the top edge
        if (h >= 30) {
            int half = (w - 2 * r) / 2, hi = Theme.alpha(0x22FFFFFF, (fill >>> 24) / 255f);
            hGradient(g, x + r, y + 1, half, 1, 0x00FFFFFF, hi);
            hGradient(g, x + r + half, y + 1, half, 1, hi, 0x00FFFFFF);
        }
    }

    /** Horizontal two-colour gradient. */
    public static void hGradient(Gfx g, int x, int y, int w, int h, int c1, int c2) {
        if (w > 0 && h > 0) g.fillGradientH(x, y, x + w, y + h, a(c1), a(c2));
    }

    private static Identifier shineTex;
    private static final int BAND = 64;

    /** One soft band of light, a texel per GUI pixel. */
    private static Identifier shineTexture() {
        if (shineTex != null) return shineTex;
        NativeImage img = new NativeImage(BAND, 4, true);
        for (int x = 0; x < BAND; x++) {
            double d = (x + 0.5 - BAND / 2.0) / (BAND / 2.0);
            double edge = 1 - d * d; // reaches exactly nothing at both ends
            int al = (int) Math.round(255 * Math.exp(-d * d * 4.5) * edge * edge);
            for (int y = 0; y < 4; y++) Tex.pixel(img, x, y, (al << 24) | 0xFFFFFF);
        }
        shineTex = MC.id("ui/shine");
        Tex.register(shineTex, "nightmatica shine", img, true);
        return shineTex;
    }

    /**
     * A slanted band of light at position {@code t} (0 = just left of the box, 1 = just right of it). Drawn
     * row by row and cut to the rounded corners, so it never leaves the box or shows an edge.
     */
    public static void shine(Gfx g, int x, int y, int w, int h, int r, float t, int c) {
        c = a(c);
        if (t <= 0 || t >= 1 || w <= 2 || h <= 2 || (c >>> 24) == 0) return;
        Identifier id = shineTexture();
        float slant = 0.35f;
        float from = x - BAND, to = x + w + h * slant;
        float left0 = from + (to - from) * t;
        for (int row = 1; row < h - 1; row++) {
            int near = Math.min(row, h - 1 - row);
            int inset = 1;
            if (near < r) {
                double dy = r - near - 0.5;
                inset = Math.max(1, (int) Math.ceil(r - Math.sqrt(Math.max(0, r * (double) r - dy * dy))));
            }
            float left = left0 - row * slant;
            int xa = Math.max(x + inset, (int) Math.ceil(left)), xb = Math.min(x + w - inset, (int) Math.floor(left + BAND));
            if (xb > xa) g.blit(id, xa, y + row, xa - left, 1, xb - xa, 1, xb - xa, 1, BAND, 4, c);
        }
    }

    public static void vGradient(Gfx g, int x, int y, int w, int h, int top, int bottom) {
        if (w > 0 && h > 0) g.fillGradient(x, y, x + w, y + h, a(top), a(bottom));
    }

    /** Rounded progress bar. */
    public static void bar(Gfx g, int x, int y, int w, int h, float frac, int color) {
        int r = h / 2;
        round(g, x, y, w, h, r, Theme.alpha(0xFF2A3142, ((color >>> 24) & 255) / 255f));
        int fw = Math.round(w * Math.max(0, Math.min(1, frac)));
        if (fw >= h) roundGradient(g, x, y, fw, h, r, color, (Theme.lerp(color, Theme.ACCENT2, 0.55f) & 0x00FFFFFF) | (color & 0xFF000000));
        else if (fw > 0) round(g, x, y, Math.max(fw, h), h, r, Theme.alpha(color, fw / (float) h));
    }

    public static void text(Gfx g, Font f, String s, int x, int y, int c, boolean shadow) {
        c = a(c);
        if ((c >>> 24) < 8) return;
        g.drawString(f, s, x, y, c, shadow);
    }

    public static void textCentered(Gfx g, Font f, String s, int cx, int y, int c) {
        text(g, f, s, cx - f.width(s) / 2, y, c, false);
    }

    /** Text drawn larger than the font's native size. */
    public static void textScaled(Gfx g, Font f, String s, int x, int y, float scale, int c, boolean shadow) {
        g.push();
        g.translate(x, y);
        g.scale(scale, scale);
        text(g, f, s, 0, 0, c, shadow);
        g.pop();
    }

    public static void gradientText(Gfx g, Font f, String s, int x, int y, int c1, int c2, boolean shadow) {
        int cx = x;
        int n = s.length();
        for (int i = 0; i < n; i++) {
            String ch = String.valueOf(s.charAt(i));
            text(g, f, ch, cx, y, Theme.lerp(c1, c2, n <= 1 ? 0 : i / (float) (n - 1)), shadow);
            cx += f.width(ch);
        }
    }

    public static String clip(Font f, String s, int maxW) {
        if (s == null) return "";
        if (f.width(s) <= maxW) return s;
        String e = "…";
        int ew = f.width(e);
        int n = s.length();
        while (n > 0 && f.width(s.substring(0, n)) + ew > maxW) n--;
        return s.substring(0, n) + e;
    }

    /** Crescent moon logo. */
    public static void moon(Gfx g, int cx, int cy, int r, int bg) {
        glow(g, cx, cy, r * 6, Theme.alpha(Theme.ACCENT, 0.35f));
        circle(g, cx, cy, r, 0xFFF3F1FF);
        circle(g, cx + r / 2 + 1, cy - r / 3, r - 1, bg);
    }

    // ------------------------------------------------------------------ easing

    public static float easeOutCubic(float t) { t = clamp01(t); float u = 1 - t; return 1 - u * u * u; }
    public static float easeOutExpo(float t) { t = clamp01(t); return t >= 1 ? 1 : 1 - (float) Math.pow(2, -10 * t); }
    public static float easeOutBack(float t) {
        t = clamp01(t);
        float c1 = 1.70158f, c3 = c1 + 1;
        return 1 + c3 * (float) Math.pow(t - 1, 3) + c1 * (float) Math.pow(t - 1, 2);
    }
    public static float easeInOut(float t) { t = clamp01(t); return t < 0.5f ? 4 * t * t * t : 1 - (float) Math.pow(-2 * t + 2, 3) / 2; }
    public static float clamp01(float t) { return t < 0 ? 0 : t > 1 ? 1 : t; }

    /** Frame-rate independent approach: moves {@code cur} towards {@code target} with time constant {@code speed} (per second). */
    public static float approach(float cur, float target, float speed, float dt) {
        return cur + (target - cur) * (1 - (float) Math.exp(-speed * dt));
    }
}
