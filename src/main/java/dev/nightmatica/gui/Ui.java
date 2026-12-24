package dev.nightmatica.gui;

import dev.nightmatica.compat.Gfx;
import dev.nightmatica.compat.MC;
import dev.nightmatica.compat.Tex;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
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

    // ------------------------------------------------------------------ glass

    /** The menu's glass while the menu is being drawn; null over the running game. */
    static Glass glass;
    static Tex.Live glassTex;
    private static int screenW = 1;

    /** One pane of glass. Does nothing in the second pass, when the finished glass is on screen already. */
    static Glass.Pane pane(float x, float y, float w, float h, float r) {
        if (glass == null || !Gfx.silent || w <= 0 || h <= 0) return new Glass.Pane();
        float s = Gfx.screenScale();
        return glass.pane(Gfx.screenX(x), Gfx.screenY(y), w * s, h * s, r * s).veil(Theme.VEIL).alpha(alpha);
    }

    /** A window floating above the page: glass, with whatever text was under it wiped away. */
    static void sheet(Gfx g, int x, int y, int w, int h, int r) {
        pane(x, y, w, h, r).tint(Theme.SHEET).veil(0).shadow(1).edge(0x30FFFFFF);
        cover(g, x, y, w, h, r);
    }

    /** Lays the finished glass over whatever was drawn there, cut to the rounded shape. */
    static void cover(Gfx g, float x, float y, float w, float h, float r) {
        if (Gfx.silent || glass == null || glassTex == null || alpha < 0.02f) return;
        float s = Gfx.screenScale(), k = glassTex.w / (float) screenW;
        float sx = Gfx.screenX(x) * k, sy = Gfx.screenY(y) * k, sw = w * s * k, sh = h * s * k, sr = Math.min(r * s * k, Math.min(sw, sh) / 2);
        int y0 = Math.max(0, Math.round(sy)), y1 = Math.min(glassTex.h, Math.round(sy + sh)), c = a(0xFFFFFFFF);
        g.push();
        g.translate((0 - Gfx.screenX(0)) / s, (0 - Gfx.screenY(0)) / s);
        g.scale(1 / (s * k), 1 / (s * k));
        for (int row = y0; row < y1; ) {
            float near = Math.min(row + .5f - sy, sy + sh - row - .5f), in = 0;
            int n = 1;
            if (near < sr) { float d = sr - Math.max(0, near); in = sr - (float) Math.sqrt(Math.max(0, sr * sr - d * d)); }
            else n = Math.max(1, Math.min(y1 - row, (int) (sy + sh - sr) - row));
            int x0 = Math.max(0, Math.round(sx + in)), x1 = Math.min(glassTex.w, Math.round(sx + sw - in));
            if (x1 > x0) g.blit(glassTex.id, x0, row, x0, row, x1 - x0, n, x1 - x0, n, glassTex.w, glassTex.h, c);
            row += n;
        }
        g.pop();
    }

    // ------------------------------------------------------------------ typeface

    private static final String CAPS = "\u1d00\u0299\u1d04\u1d05\u1d07\ua730\u0262\u029c\u026a\u1d0a\u1d0b\u029f\u1d0d\u0274\u1d0f\u1d18\u01eb\u0280\ua731\u1d1b\u1d1c\u1d20\u1d21x\u028f\u1d22";
    private static final Map<String, String> CAPPED = new HashMap<>();
    /** Size of normal menu text. Always a whole number of screen pixels per font pixel, so letters stay crisp. */
    static float size = 0.75f;
    private static float gui = 3;

    /** Call before drawing: picks the text size that fits the current GUI scale. */
    public static void frame() {
        var win = Minecraft.getInstance().getWindow();
        float g = Math.max(1, (float) win.getGuiScale());
        screenW = Math.max(1, win.getGuiScaledWidth());
        float want = g <= 1.5f ? 1 : Math.max(1, Math.round(0.74f * g)) / g;
        if (want != size || g != gui) { size = want; gui = g; CLIPPED.clear(); }
    }

    /** Bold small capitals, the menu's typeface. */
    public static String caps(String s) {
        if (CAPPED.size() > 6000) CAPPED.clear();
        return CAPPED.computeIfAbsent(s, t -> {
            StringBuilder b = new StringBuilder("\u00a7l");
            for (int i = 0; i < t.length(); i++) {
                char c = Character.toLowerCase(t.charAt(i));
                if (c == '\u2026') b.append("...");
                else b.append(c >= 'a' && c <= 'z' ? CAPS.charAt(c - 'a') : c == '\u00a7' ? '?' : t.charAt(i));
            }
            return b.toString();
        });
    }

    /** Characters that are drawn as line icons, in the order of the icon sheet (tools/MakeIcons.java). */
    private static final String GLYPHS = "\u2302\u2b1a\u2b07\u25a6\u2630\u25c8\u2725\u26a1\u2692\u25d0\u266b\u2699\u21c4\u263e\u2605\u2606"
            + "\u2315\u27f2\u27f3\u21b6\u21ea\u2715\u2714\u2922\u232b\u25a4\u25a0\u25a3\u203a\u26a0\u2338\u25b6\u275a\u23ed\u25c9\u2691\u2192\u2190\u271a\u270e\u2726\u2913\u25f7\u2316\u2212\u29c9\u25cc\u2328";
    private static final int ICON_W = 11;
    private static Identifier sheet;

    private static int glyph(char c) {
        if (c < 0x2000) return -1;
        return c == '\u2716' ? GLYPHS.indexOf('\u2715') : c == '\u266a' ? GLYPHS.indexOf('\u266b') : c == '\u21e2' ? GLYPHS.indexOf('\u2192') : GLYPHS.indexOf(c);
    }

    /** One icon, centred. */
    public static void icon(Gfx g, char c, float cx, float cy, float s, int color, float turn) {
        color = a(color);
        int i = glyph(c);
        if (Gfx.silent || i < 0 || (color >>> 24) < 5) return;
        if (sheet == null) {
            sheet = MC.id("ui/icons");
            try (var in = Ui.class.getResourceAsStream("/assets/nightmatica/textures/gui/icons.png")) { Tex.register(sheet, "nightmatica icons", NativeImage.read(in), true); }
            catch (java.io.IOException e) { throw new IllegalStateException(e); }
        }
        g.push();
        g.translate(cx, cy);
        if (turn != 0) g.rotate(turn);
        g.scale(s / 32f, s / 32f);
        g.blit(sheet, -16, -16, i % 8 * 64, i / 8 * 64, 32, 32, 64, 64, 512, 384, color);
        g.pop();
    }

    /** Width of a text drawn with {@link #text}. */
    public static int w(String s) {
        Font f = Minecraft.getInstance().font;
        float w = 0;
        int from = 0;
        for (int i = 0; i < s.length(); i++) if (glyph(s.charAt(i)) >= 0) {
            if (i > from) w += f.width(caps(s.substring(from, i)));
            w += ICON_W;
            from = i + 1;
        }
        if (from < s.length()) w += f.width(caps(from == 0 ? s : s.substring(from)));
        return (int) Math.ceil(w * size);
    }

    /** Splits a text into lines no wider than {@code maxW}; the last line gets dots when there is more. */
    public static List<String> wrap(String s, int maxW, int maxLines) {
        List<String> out = new ArrayList<>();
        String line = "";
        String[] words = s.trim().split("\\s+");
        for (int i = 0; i < words.length; i++) {
            String next = line.isEmpty() ? words[i] : line + " " + words[i];
            if (!line.isEmpty() && w(next) > maxW) {
                if (out.size() == maxLines - 1) {
                    out.add(clip(null, line + " " + String.join(" ", java.util.Arrays.copyOfRange(words, i, words.length)), maxW));
                    return out;
                }
                out.add(clip(null, line, maxW));
                line = words[i];
            } else line = next;
        }
        if (!line.isEmpty()) out.add(clip(null, line, maxW));
        return out;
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
        if (glass != null && h > 6) { // coloured glass
            pane(x, y, w, h, r).tint(Theme.alpha(Theme.lerp(c1, c2, 0.4f), 0.72f)).shadow(0.5f);
            return;
        }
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
        if (glass != null) return; // glass casts its own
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

    /** Card over the running game. {@code fade} fades it. */
    public static void panel(Gfx g, int x, int y, int w, int h, float fade) {
        float old = alpha;
        alpha *= fade;
        shadow(g, x, y + 2, w, h, 8, 0x55000000);
        flat(g, x, y, w, h, Math.min(10, h / 2), Theme.HUD, Theme.HUD_EDGE);
        alpha = old;
    }

    private static void flat(Gfx g, int x, int y, int w, int h, int r, int fill, int edge) {
        round(g, x, y, w, h, r, fill);
        roundOutline(g, x, y, w, h, r, edge);
        int half = (w - 2 * r) / 2; // light catching the top edge
        hGradient(g, x + r, y, half, 1, 0x00FFFFFF, 0x66FFFFFF);
        hGradient(g, x + r + half, y, half, 1, 0x66FFFFFF, 0x00FFFFFF);
    }

    public static void card(Gfx g, int x, int y, int w, int h, int fill, int edge) {
        card(g, x, y, w, h, 10, fill, edge);
    }

    public static void card(Gfx g, int x, int y, int w, int h, int r, int fill, int edge) {
        if (glass != null) pane(x, y, w, h, r).tint(fill).edge(edge).shadow(0.35f);
        else flat(g, x, y, w, h, r, Theme.HUD, Theme.HUD_EDGE);
    }

    /** Every button of the menu. {@code hv}, {@code press} and {@code sel} are 0..1. */
    static void button(Gfx g, int x, int y, int w, int h, String label, Widgets.Style st, float hv, float press, float sel) {
        float in = press * 1.3f - hv * 0.7f;
        int tint = switch (st) {
            case PRIMARY -> Theme.alpha(Theme.lerp(Theme.ACCENT, Theme.ACCENT2, 0.15f + 0.35f * hv), 0.8f);
            case DANGER -> Theme.lerp(0x40FF4A66, 0xB0F0405C, hv);
            case CHIP -> Theme.lerp(Theme.lerp(Theme.CARD, Theme.CARD_HI, hv), Theme.alpha(Theme.ACCENT, 0.8f), sel);
            case ICON, FLAT -> Theme.lerp(0x08FFFFFF, Theme.CARD_HI, Math.max(hv, sel));
            default -> Theme.lerp(0x1CFFFFFF, 0x40FFFFFF, hv);
        };
        pane(x + in, y + in, w - in * 2, h - in * 2, h / 2f).tint(tint).glow(hv * 0.16f + press * 0.25f).shadow(0.3f + hv * 0.4f);
        int color = st == Widgets.Style.CHIP || st == Widgets.Style.ICON || st == Widgets.Style.FLAT ? Theme.lerp(Theme.MUTED, Theme.TEXT, Math.max(hv, sel)) : Theme.TEXT;
        textFit(g, label, x + w / 2f, y + h / 2f, w - Math.min(12, h / 2), color);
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
        round(g, x, y, w, h, r, Theme.alpha(Theme.TRACK, ((color >>> 24) & 255) / 255f));
        int fw = Math.round(w * Math.max(0, Math.min(1, frac)));
        if (fw >= h) roundGradient(g, x, y, fw, h, r, color, (Theme.lerp(color, Theme.ACCENT2, 0.55f) & 0x00FFFFFF) | (color & 0xFF000000));
        else if (fw > 0) round(g, x, y, Math.max(fw, h), h, r, Theme.alpha(color, fw / (float) h));
    }

    /** Text in the menu's typeface; {@code y} is the top of a normal 8 pixel line. */
    public static void text(Gfx g, Font f, String s, float x, float y, int c, boolean shadow) {
        c = a(c);
        if (Gfx.silent || (c >>> 24) < 8 || s.isEmpty()) return;
        g.push();
        g.translate(x, y + Math.round(4 * (1 - size) * gui) / gui);
        g.scale(size, size);
        int at = 0, from = 0;
        float old = alpha;
        alpha = 1; // already part of c
        for (int i = 0; i <= s.length(); i++) {
            boolean end = i == s.length();
            if (!end && glyph(s.charAt(i)) < 0) continue;
            if (i > from) {
                String t = caps(s.substring(from, i));
                g.drawString(f, t, at, 0, c, true);
                at += f.width(t);
            }
            if (!end) { icon(g, s.charAt(i), at + ICON_W / 2f - 0.5f, 3.7f, 11, c, 0); at += ICON_W; }
            from = i + 1;
        }
        alpha = old;
        g.pop();
    }

    public static void textCentered(Gfx g, Font f, String s, int cx, int y, int c) {
        text(g, f, s, cx - w(s) / 2, y, c, false);
    }

    /** Centred on a point, a little smaller when it would not fit, cut only as a last resort. */
    static void textFit(Gfx g, String s, float cx, float cy, int maxW, int c) {
        if (Gfx.silent) return;
        Font f = Minecraft.getInstance().font;
        int w = w(s);
        float k = 1;
        if (w > maxW) {
            k = Math.max(0.72f, maxW / (float) w);
            if (w * k > maxW + 1) { s = clip(f, s, (int) (maxW / k)); w = w(s); }
        }
        g.push();
        g.translate(cx, cy);
        g.scale(k, k);
        text(g, f, s, Math.round(-w / 2f), -4, c, true);
        g.pop();
    }

    /** Text drawn larger than normal. */
    public static void textScaled(Gfx g, Font f, String s, int x, int y, float scale, int c, boolean shadow) {
        scale = Math.max(1, Math.round(scale * size * gui)) / (size * gui); // whole pixels again
        g.push();
        g.translate(x, y);
        g.scale(scale, scale);
        text(g, f, s, 0, 0, c, shadow);
        g.pop();
    }

    private static final Map<String, String> CLIPPED = new HashMap<>();

    /** Cuts a text with dots so that it fits. */
    public static String clip(Font f, String s, int maxW) {
        if (s == null || maxW <= 0) return "";
        if (CLIPPED.size() > 3000) CLIPPED.clear();
        return CLIPPED.computeIfAbsent(maxW + "|" + s, k -> {
            if (w(s) <= maxW) return s;
            int lo = 0, hi = s.length();
            while (lo < hi) { int mid = (lo + hi + 1) / 2; if (w(s.substring(0, mid) + "...") <= maxW) lo = mid; else hi = mid - 1; }
            return s.substring(0, lo).stripTrailing() + "...";
        });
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
