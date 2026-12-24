package dev.nightmatica.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Liquid glass, computed per pixel on the processor: every pane bends the picture behind it at its rim, splits colours
 * a little like real glass, blurs what is behind it, and carries a highlight that follows the mouse. Panes of one group
 * melt into each other. Uses no shaders, so it looks the same on every Minecraft version and graphics driver.
 */
public final class Glass {
    /** x, y, w, h, r in screen (GUI) units. */
    public static final class Pane {
        float x, y, w, h, r;
        int tint;
        /** 0..1: how strongly the rim bends light; 0..1 shadow; extra brightness; overall opacity. */
        float bend = 1, shadow = 1, glow, alpha = 1;
        /** Panes with the same group above 0 flow together. */
        int group;
        float cx0 = -1e9f, cy0 = -1e9f, cx1 = 1e9f, cy1 = 1e9f;

        /** Colour of the glass this pane lies on, so that it is not brighter than its surroundings. */
        int veil;
        public Pane veil(int argb) { veil = argb; return this; }
        /** Colour (and strength, as alpha) of the bright outline; 0 = plain white light. */
        int edge;
        public Pane edge(int argb) { edge = argb; return this; }
        public Pane tint(int argb) { tint = argb; return this; }
        public Pane bend(float b) { bend = b; return this; }
        public Pane shadow(float s) { shadow = s; return this; }
        public Pane glow(float g) { glow = g; return this; }
        public Pane alpha(float a) { alpha = a; return this; }
        public Pane group(int g) { group = g; return this; }
    }

    private final List<Pane> panes = new ArrayList<>();
    public int w, h;
    private float k = 1;
    public int[] out = new int[0];
    private int[] back = new int[0], blur = new int[0], base;
    private int bw, bh, baseW, baseH;
    private float[] aur = new float[0];
    private int aw, ah;
    private float clipX0 = -1e9f, clipY0 = -1e9f, clipX1 = 1e9f, clipY1 = 1e9f;

    // ---- the picture behind the glass ----

    /** @param px 0xRRGGBB pixels of the world behind the menu, any size; null for the built-in evening sky */
    public void backdrop(int[] px, int pw, int ph) { base = px; baseW = pw; baseH = ph; back = new int[0]; lastSig = 0; }

    private float backDim;

    private void prepare(float dim) {
        if (back.length == w * h && dim == backDim) return;
        backDim = dim;
        back = new int[w * h];
        int[] src = new int[w * h];
        IntStream.range(0, h).parallel().forEach(y -> {
            for (int x = 0; x < w; x++) {
                int c;
                if (base != null) c = base[Math.min(baseH - 1, y * baseH / h) * baseW + Math.min(baseW - 1, x * baseW / w)] & 0xFFFFFF;
                else {
                    float t = y / (float) h, u = x / (float) w, hill = .72f + .07f * (float) Math.sin(u * 7) + .04f * (float) Math.sin(u * 17 + 1);
                    c = mix(0x1b2350, 0xd98aa8, clamp(t * 1.25f));
                    if (t > hill) c = mix(0x27306a, 0x141a3c, (t - hill) / (1 - hill));
                    else if (t > hill - .1f + .05f * (float) Math.sin(u * 11 + 2)) c = mix(c, 0x3a4384, .55f);
                }
                src[y * w + x] = c;
            }
        });
        int[] soft = box(box(src, w, h, Math.max(1, w / 260)), w, h, Math.max(1, w / 260));
        IntStream.range(0, h).parallel().forEach(y -> {
            for (int x = 0; x < w; x++) {
                float u = x / (float) w - .5f, v = y / (float) h - .5f, l = 1 - dim - (u * u + v * v) * .45f;
                back[y * w + x] = scale(soft[y * w + x], l);
            }
        });
        bw = Math.max(1, w / 4); bh = Math.max(1, h / 4);
        int[] q = new int[bw * bh];
        for (int y = 0; y < bh; y++) for (int x = 0; x < bw; x++) q[y * bw + x] = soft[Math.min(h - 1, y * 4 + 2) * w + Math.min(w - 1, x * 4 + 2)];
        int r = Math.max(1, bw / 60);
        blur = box(box(box(q, bw, bh, r), bw, bh, r), bw, bh, r);
    }

    private static int[] box(int[] s, int w, int h, int r) {
        int[] t = new int[s.length], o = new int[s.length];
        float n = 1f / (r * 2 + 1);
        IntStream.range(0, h).parallel().forEach(y -> {
            int a = 0, b = 0, c = 0;
            for (int i = -r; i <= r; i++) { int p = s[y * w + Math.max(0, Math.min(w - 1, i))]; a += p >> 16 & 255; b += p >> 8 & 255; c += p & 255; }
            for (int x = 0; x < w; x++) {
                t[y * w + x] = (int) (a * n + .5f) << 16 | (int) (b * n + .5f) << 8 | (int) (c * n + .5f);
                int p = s[y * w + Math.min(w - 1, x + r + 1)], q = s[y * w + Math.max(0, x - r)];
                a += (p >> 16 & 255) - (q >> 16 & 255); b += (p >> 8 & 255) - (q >> 8 & 255); c += (p & 255) - (q & 255);
            }
        });
        IntStream.range(0, w).parallel().forEach(x -> {
            int a = 0, b = 0, c = 0;
            for (int i = -r; i <= r; i++) { int p = t[Math.max(0, Math.min(h - 1, i)) * w + x]; a += p >> 16 & 255; b += p >> 8 & 255; c += p & 255; }
            for (int y = 0; y < h; y++) {
                o[y * w + x] = (int) (a * n + .5f) << 16 | (int) (b * n + .5f) << 8 | (int) (c * n + .5f);
                int p = t[Math.min(h - 1, y + r + 1) * w + x], q = t[Math.max(0, y - r) * w + x];
                a += (p >> 16 & 255) - (q >> 16 & 255); b += (p >> 8 & 255) - (q >> 8 & 255); c += (p & 255) - (q & 255);
            }
        });
        return o;
    }

    // ---- collecting ----

    public void begin(int pixelW, int pixelH, float pixelsPerUnit) {
        if (pixelW != w || pixelH != h) { w = pixelW; h = pixelH; out = new int[w * h]; back = new int[0]; }
        k = pixelsPerUnit;
        panes.clear();
        noClip();
    }
    public void clip(float x0, float y0, float x1, float y1) { clipX0 = x0; clipY0 = y0; clipX1 = x1; clipY1 = y1; }
    public void noClip() { clipX0 = clipY0 = -1e9f; clipX1 = clipY1 = 1e9f; }

    public Pane pane(float x, float y, float w, float h, float r) {
        Pane p = new Pane();
        p.x = x; p.y = y; p.w = Math.max(.01f, w); p.h = Math.max(.01f, h); p.r = Math.min(r, Math.min(p.w, p.h) / 2);
        p.cx0 = clipX0; p.cy0 = clipY0; p.cx1 = clipX1; p.cy1 = clipY1;
        panes.add(p);
        return p;
    }

    // ---- drawing ----

    /**
     * @param time seconds, moves the coloured light in the background
     * @param mx,my mouse in screen units: the light source of the highlights
     * @param open 0..1 while the menu appears
     * @return false when the last picture is still right
     */
    public boolean render(float time, float mx, float my, float open, float dim, float strength, int accent, boolean calm) {
        long sig = signature(mx, my, open, dim, strength, accent);
        long now = System.nanoTime();
        // nothing moved: the drifting light alone does not need every frame
        if (sig == lastSig && back.length == w * h && now - lastAt < (calm ? 500_000_000L : 45_000_000L)) return false;
        lastSig = sig;
        lastAt = now;
        prepare(dim);
        aurora(calm ? 0 : time, accent, open);
        IntStream.range(0, h).parallel().forEach(y -> {
            float ay = y * (ah - 1f) / h;
            int a0 = (int) ay;
            float fy = ay - a0;
            for (int x = 0, i = y * w; x < w; x++, i++) {
                int c = back[i];
                float ax = x * (aw - 1f) / w;
                int b0 = (int) ax, j = (a0 * aw + b0) * 3;
                float fx = ax - b0;
                float r = bil(j, fx, fy), g = bil(j + 1, fx, fy), b = bil(j + 2, fx, fy);
                out[i] = 0xFF000000 | Math.min(255, (int) ((c >> 16 & 255) + r)) << 16 | Math.min(255, (int) ((c >> 8 & 255) + g)) << 8 | Math.min(255, (int) ((c & 255) + b));
            }
        });
        for (int i = 0; i < panes.size(); i++) {
            Pane p = panes.get(i);
            if (p.group > 0) {
                boolean first = true;
                for (int j = 0; j < i; j++) if (panes.get(j).group == p.group) first = false;
                if (!first) continue;
                List<Pane> l = new ArrayList<>();
                for (Pane q : panes) if (q.group == p.group) l.add(q);
                draw(l, mx * k, my * k, strength);
            } else draw(List.of(p), mx * k, my * k, strength);
        }
        return true;
    }

    private long lastSig, lastAt;

    /** @return a number that changes whenever the finished picture would (apart from the slow light behind it) */
    private long signature(float mx, float my, float open, float dim, float strength, int accent) {
        long s = 17;
        s = mix(s, Math.round(mx * 2)); s = mix(s, Math.round(my * 2)); s = mix(s, Math.round(open * 500));
        s = mix(s, Float.floatToIntBits(dim)); s = mix(s, Float.floatToIntBits(strength)); s = mix(s, accent); s = mix(s, w * 31L + h);
        for (Pane p : panes) {
            for (float f : new float[]{p.x, p.y, p.w, p.h, p.cx0, p.cy0, p.cx1, p.cy1}) s = mix(s, Math.round(f * k * 8));
            s = mix(s, p.tint); s = mix(s, p.edge); s = mix(s, p.veil); s = mix(s, p.group);
            s = mix(s, Math.round(p.glow * 200) * 1000003L + Math.round(p.alpha * 200) * 1009L + Math.round(p.shadow * 50));
        }
        return s;
    }

    private static long mix(long s, long v) { s = (s ^ v) * 0x9E3779B97F4A7C15L; return s ^ s >>> 29; }

    public boolean hasBackdrop() { return base != null; }

    private float bil(int j, float fx, float fy) {
        float a = aur[j] + (aur[j + 3] - aur[j]) * fx, b = aur[j + aw * 3] + (aur[j + aw * 3 + 3] - aur[j + aw * 3]) * fx;
        return a + (b - a) * fy;
    }

    private void aurora(float t, int accent, float open) {
        aw = 49; ah = 29;
        if (aur.length != aw * (ah + 1) * 3) aur = new float[aw * (ah + 1) * 3];
        int[] col = {accent, 0x8f6bff, 0xff7fb0, 0x3fc8ff};
        for (int y = 0; y <= ah; y++) for (int x = 0; x < aw; x++) {
            float u = x / (aw - 1f), v = y / (ah - 1f) * .6f, r = 0, g = 0, b = 0;
            for (int i = 0; i < 4; i++) {
                float px = .5f + .46f * (float) Math.sin(t * (.043f + .011f * i) + i * 1.9f), py = .3f + .28f * (float) Math.cos(t * (.037f + .013f * i) + i * 2.7f), s = .055f + .015f * i;
                float e = (float) Math.exp(-((u - px) * (u - px) + (v - py) * (v - py)) / s) * .34f * open;
                r += (col[i] >> 16 & 255) * e; g += (col[i] >> 8 & 255) * e; b += (col[i] & 255) * e;
            }
            int j = (y * aw + x) * 3;
            aur[j] = r; aur[j + 1] = g; aur[j + 2] = b;
        }
    }

    /** Distance to a rounded rectangle with soft, superellipse-like corners; negative inside. n receives the outward direction. */
    private static float sdf(Pane p, float k, float px, float py, float[] n) {
        float hw = p.w * k / 2, hh = p.h * k / 2, r = p.r * k, x = px - p.x * k - hw, y = py - p.y * k - hh;
        float sx = x < 0 ? -1 : 1, sy = y < 0 ? -1 : 1, qx = Math.abs(x) - hw + r, qy = Math.abs(y) - hh + r;
        if (qx > 0 && qy > 0) {
            float l = (float) Math.sqrt(qx * qx + qy * qy), m = qx * qy / (l * l + 1e-6f); // m: 0 at the sides, .5 on the diagonal
            n[0] = sx * qx / l; n[1] = sy * qy / l;
            return l * (1 - .09f * m * m * 4 * .5f) - r;
        }
        if (qx > qy) { n[0] = sx; n[1] = 0; return qx - r; }
        n[0] = 0; n[1] = sy;
        return qy - r;
    }

    private void draw(List<Pane> l, float mx, float my, float strength) {
        Pane p = l.get(0);
        if (p.alpha <= .004f) return;
        float pad = 2 + (p.shadow > 0 ? 13 * k : 0) + (l.size() > 1 ? 6 * k : 0), x0 = 1e9f, y0 = 1e9f, x1 = -1e9f, y1 = -1e9f;
        for (Pane q : l) { x0 = Math.min(x0, q.x * k); y0 = Math.min(y0, q.y * k); x1 = Math.max(x1, (q.x + q.w) * k); y1 = Math.max(y1, (q.y + q.h) * k); }
        int ix0 = Math.max(0, (int) Math.floor(Math.max(x0 - pad, p.cx0 * k))), iy0 = Math.max(0, (int) Math.floor(Math.max(y0 - pad, p.cy0 * k)));
        int ix1 = Math.min(w, (int) Math.ceil(Math.min(x1 + pad, p.cx1 * k))), iy1 = Math.min(h, (int) Math.ceil(Math.min(y1 + pad, p.cy1 * k)));
        if (ix0 >= ix1 || iy0 >= iy1) return;
        float small = Math.min(x1 - x0, y1 - y0), rim = Math.max(2.2f, Math.min(12 * k, small * .36f)), top = y0, tall = Math.max(1, y1 - y0);
        float ta = (p.tint >>> 24) / 255f, tr = p.tint >> 16 & 255, tg = p.tint >> 8 & 255, tb = p.tint & 255;
        float va = (p.veil >>> 24) / 255f, vr = p.veil >> 16 & 255, vg = p.veil >> 8 & 255, vb = p.veil & 255, sat = va > 0 ? 1.08f : 1.28f;
        float ea = (p.edge >>> 24) / 255f, er = p.edge >> 16 & 255, eg = p.edge >> 8 & 255, eb = p.edge & 255;
        float cx = (x0 + x1) / 2, cy = (y0 + y1) / 2, lx = mx - cx, ly = my - cy - 160 * k, ll = (float) Math.sqrt(lx * lx + ly * ly) + 1;
        float dx = lx / ll, dy = ly / ll, push = 30 * k * p.bend * strength * Math.min(1, small / (34 * k)), shR = 13 * k, shY = 3.5f * k;
        java.util.function.IntConsumer row = y -> {
            float[] n = new float[2], m = new float[2];
            for (int x = ix0; x < ix1; x++) {
                float px = x + .5f, py = y + .5f, d = sdf(l.get(0), k, px, py, n);
                for (int i = 1; i < l.size(); i++) { // smooth union: neighbouring drops pull towards each other
                    float e = sdf(l.get(i), k, px, py, m), s = 9 * k, t = clamp(.5f + .5f * (e - d) / s);
                    d = e + (d - e) * t - s * t * (1 - t);
                    n[0] = m[0] + (n[0] - m[0]) * t; n[1] = m[1] + (n[1] - m[1]) * t;
                }
                int i = y * w + x, under = out[i];
                if (d > .8f) {
                    if (p.shadow <= 0) continue;
                    float s = l.size() == 1 ? sdf(p, k, px, py - shY, m) : d;
                    if (s >= shR) continue;
                    float a = 1 - Math.max(0, s) / shR;
                    out[i] = 0xFF000000 | scale(under, 1 - a * a * .30f * p.shadow * p.alpha);
                    continue;
                }
                float cover = clamp(.5f - d) * p.alpha, e = -d, t = clamp(1 - e / rim), lens = 1 - (float) Math.sqrt(Math.max(0, 1 - t * t));
                float off = lens * push;
                float r, g, b;
                if (off > .4f) { // each colour is bent by a slightly different amount
                    r = sample(px - n[0] * off * .82f, py - n[1] * off * .82f, 16);
                    g = sample(px - n[0] * off, py - n[1] * off, 8);
                    b = sample(px - n[0] * off * 1.18f, py - n[1] * off * 1.18f, 0);
                } else { r = sample(px, py, 16); g = sample(px, py, 8); b = sample(px, py, 0); }
                // what lies under this pane inside the menu shines through a little
                int j = Math.min(ah - 1, y * (ah - 1) / h) * aw * 3 + Math.min(aw - 2, x * (aw - 1) / w) * 3;
                r += aur[j] * .8f; g += aur[j + 1] * .8f; b += aur[j + 2] * .8f;
                r += (vr - r) * va; g += (vg - g) * va; b += (vb - b) * va;
                r = r * .55f + (under >> 16 & 255) * .45f; g = g * .55f + (under >> 8 & 255) * .45f; b = b * .55f + (under & 255) * .45f;
                float lum = r * .3f + g * .59f + b * .11f;
                r = lum + (r - lum) * sat; g = lum + (g - lum) * sat; b = lum + (b - lum) * sat;
                r += (tr - r) * ta; g += (tg - g) * ta; b += (tb - b) * ta;
                float f = (py - top) / tall, sheen = 13 * (1 - f) * (1 - f) + p.glow * 60;
                float face = n[0] * dx + n[1] * dy, lit = Math.max(0, face), opp = Math.max(0, -face);
                float line = clamp(1.25f - Math.abs(e - .9f) / Math.max(1f, .55f * k)); // the thin bright outline
                float hi = line * (26 + 175 * lit * lit * lit + 95 * opp * opp * opp) + t * t * t * (14 + 40 * lit * lit);
                float add = sheen + hi * (.35f + .65f * Math.min(1, p.bend));
                if (ea > 0) { float q = ea * clamp(line + t * t * .55f); r += (er - r) * q; g += (eg - g) * q; b += (eb - b) * q; }
                int cr = byt(r + add), cg = byt(g + add), cb = byt(b + add);
                if (cover >= .996f) out[i] = 0xFF000000 | cr << 16 | cg << 8 | cb;
                else out[i] = 0xFF000000 | mix(under & 0xFFFFFF, cr << 16 | cg << 8 | cb, cover);
            }
        };
        if ((long) (ix1 - ix0) * (iy1 - iy0) > 12000) IntStream.range(iy0, iy1).parallel().forEach(row);
        else for (int y = iy0; y < iy1; y++) row.accept(y);
    }

    /** One colour channel of the blurred background. */
    private float sample(float x, float y, int sh) {
        x = x / 4 - .5f; y = y / 4 - .5f;
        if (x < 0) x = 0; else if (x > bw - 1.001f) x = Math.max(0, bw - 1.001f);
        if (y < 0) y = 0; else if (y > bh - 1.001f) y = Math.max(0, bh - 1.001f);
        int a = (int) x, b = (int) y, i = b * bw + a, r = a < bw - 1 ? 1 : 0, dn = b < bh - 1 ? bw : 0;
        float fx = x - a, fy = y - b;
        float p = (blur[i] >> sh & 255) * (1 - fx) + (blur[i + r] >> sh & 255) * fx, q = (blur[i + dn] >> sh & 255) * (1 - fx) + (blur[i + dn + r] >> sh & 255) * fx;
        return p + (q - p) * fy;
    }

    static float clamp(float v) { return v < 0 ? 0 : v > 1 ? 1 : v; }
    private static int byt(float v) { return v < 0 ? 0 : v > 255 ? 255 : (int) v; }
    private static int scale(int c, float f) { if (f < 0) f = 0; return (int) ((c >> 16 & 255) * f) << 16 | (int) ((c >> 8 & 255) * f) << 8 | (int) ((c & 255) * f); }
    public static int mix(int a, int b, float t) {
        return (int) ((a >> 16 & 255) + ((b >> 16 & 255) - (a >> 16 & 255)) * t) << 16 | (int) ((a >> 8 & 255) + ((b >> 8 & 255) - (a >> 8 & 255)) * t) << 8 | (int) ((a & 255) + ((b & 255) - (a & 255)) * t);
    }
}
