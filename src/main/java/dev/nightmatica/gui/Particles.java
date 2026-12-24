package dev.nightmatica.gui;

import dev.nightmatica.compat.Gfx;
import dev.nightmatica.NmConfig;

import java.util.Random;

/**
 * Ambient background: a twinkling starfield, slow aurora blobs, soft motes drifting upwards through a
 * gentle flow field (joined by faint constellation lines), shooting stars, plus a foreground layer of
 * click sparkles, ripples and a cursor trail. Everything is a few textured quads.
 */
public final class Particles {
    private final Random rnd = new Random();
    private float[] x, y, vx, vy, size, phase, speed, tint;
    private int n;
    private float time;
    private float shootT = -1, shootX, shootY;

    // starfield
    private static final int STARS = 150;
    private final float[] sx = new float[STARS], sy = new float[STARS], sp = new float[STARS], ss = new float[STARS];

    // foreground sparks (ring buffer)
    private static final int SPARKS = 420;
    private final float[] kx = new float[SPARKS], ky = new float[SPARKS], kvx = new float[SPARKS], kvy = new float[SPARKS],
            klife = new float[SPARKS], kmax = new float[SPARKS], ksize = new float[SPARKS];
    private final int[] kcol = new int[SPARKS];
    private int kNext;

    // ripples
    private static final int RIPPLES = 12;
    private final float[] rx = new float[RIPPLES], ry = new float[RIPPLES], rt = new float[RIPPLES];
    private final int[] rc = new int[RIPPLES];
    private int rNext;

    private double lastMx = Double.NaN, lastMy;
    private float trailAcc;

    public Particles(int count) {
        resize(count);
        for (int i = 0; i < STARS; i++) {
            sx[i] = rnd.nextFloat(); sy[i] = rnd.nextFloat(); sp[i] = rnd.nextFloat() * 6.283f; ss[i] = 0.4f + rnd.nextFloat() * 1.6f;
        }
        for (int i = 0; i < RIPPLES; i++) rt[i] = -1;
    }

    public void resize(int count) {
        if (count == n && x != null) return;
        n = count;
        x = new float[n]; y = new float[n]; vx = new float[n]; vy = new float[n];
        size = new float[n]; phase = new float[n]; speed = new float[n]; tint = new float[n];
        for (int i = 0; i < n; i++) spawn(i, true);
    }

    private void spawn(int i, boolean anywhere) {
        x[i] = rnd.nextFloat();
        y[i] = anywhere ? rnd.nextFloat() : 1.02f + rnd.nextFloat() * 0.05f;
        float big = rnd.nextFloat();
        size[i] = big < 0.08f ? 3 + rnd.nextFloat() * 2 : 1 + rnd.nextFloat() * 1.6f;
        speed[i] = 0.008f + rnd.nextFloat() * 0.022f;
        phase[i] = rnd.nextFloat() * 6.283f;
        tint[i] = rnd.nextFloat();
        vx[i] = 0; vy[i] = 0;
    }

    // ------------------------------------------------------------------ effects API

    /** A small burst of sparkles and a ripple ring, e.g. on click. */
    public void burst(double px, double py, int color, int count) {
        for (int i = 0; i < count; i++) {
            float a = rnd.nextFloat() * 6.283f, v = 35 + rnd.nextFloat() * 110;
            spark((float) px, (float) py, (float) Math.cos(a) * v, (float) Math.sin(a) * v - 20, 0.45f + rnd.nextFloat() * 0.45f,
                    rnd.nextFloat() < 0.3f ? 0xFFFFFFFF : color, 1 + rnd.nextFloat() * 1.5f);
        }
        ripple(px, py, color);
    }

    public void ripple(double px, double py, int color) {
        rx[rNext] = (float) px; ry[rNext] = (float) py; rt[rNext] = 0; rc[rNext] = color;
        rNext = (rNext + 1) % RIPPLES;
    }

    private void spark(float px, float py, float vx0, float vy0, float life, int color, float sz) {
        int i = kNext;
        kNext = (kNext + 1) % SPARKS;
        kx[i] = px; ky[i] = py; kvx[i] = vx0; kvy[i] = vy0; klife[i] = life; kmax[i] = life; kcol[i] = color; ksize[i] = sz;
    }

    // ------------------------------------------------------------------ simulation

    /** @param motion speed multiplier (0.25 when animations are off) */
    public void tick(float dt, int w, int h, double mx, double my, float motion) {
        time += dt;
        NmConfig cfg = NmConfig.get();
        // cursor trail
        if (!Double.isNaN(lastMx) && cfg.cursorTrail && motion > 0.3f) {
            double ddx = mx - lastMx, ddy = my - lastMy;
            double dist = Math.sqrt(ddx * ddx + ddy * ddy);
            trailAcc += (float) dist;
            while (trailAcc > 7) {
                trailAcc -= 7;
                float f = rnd.nextFloat();
                spark((float) (mx - ddx * f), (float) (my - ddy * f), (rnd.nextFloat() - 0.5f) * 12, -6 - rnd.nextFloat() * 10,
                        0.35f + rnd.nextFloat() * 0.35f, rnd.nextFloat() < 0.5f ? Theme.ACCENT2 : Theme.ACCENT, 0.8f + rnd.nextFloat());
            }
        }
        lastMx = mx; lastMy = my;
        for (int i = 0; i < SPARKS; i++) {
            if (klife[i] <= 0) continue;
            klife[i] -= dt;
            float drag = (float) Math.pow(0.04, dt);
            kvx[i] *= drag; kvy[i] *= drag;
            kvy[i] -= 4 * dt; // float upwards gently
            kx[i] += kvx[i] * dt; ky[i] += kvy[i] * dt;
        }
        for (int i = 0; i < RIPPLES; i++) if (rt[i] >= 0) { rt[i] += dt * 1.8f; if (rt[i] > 1) rt[i] = -1; }

        if (n == 0) return;
        float t = time * 0.25f;
        for (int i = 0; i < n; i++) {
            float px = x[i], py = y[i];
            float fx = (float) (Math.sin(py * 5.1 + t + phase[i]) + 0.5 * Math.sin(py * 11.3 - t * 1.7)) * 0.010f;
            float fy = -speed[i] + (float) Math.cos(px * 4.3 + t * 0.8 + phase[i]) * 0.004f;
            double dx = px * w - mx, dy = py * h - my;
            double d2 = dx * dx + dy * dy;
            if (d2 < 3600 && d2 > 1) {
                double f = (1 - Math.sqrt(d2) / 60) * 0.06;
                fx += (float) (dx / Math.sqrt(d2) * f);
                fy += (float) (dy / Math.sqrt(d2) * f);
            }
            vx[i] += (fx - vx[i]) * Math.min(1, dt * 2.5f);
            vy[i] += (fy - vy[i]) * Math.min(1, dt * 2.5f);
            x[i] += vx[i] * dt * motion;
            y[i] += vy[i] * dt * motion;
            if (y[i] < -0.05f || x[i] < -0.05f || x[i] > 1.05f) spawn(i, false);
        }
        if (shootT < 0 && motion > 0.01f && rnd.nextFloat() < dt * 0.14f) {
            shootT = 0; shootX = 0.3f + rnd.nextFloat() * 0.7f; shootY = rnd.nextFloat() * 0.35f;
        }
        if (shootT >= 0) { shootT += dt * 0.9f; if (shootT > 1) shootT = -1; }
    }

    // ------------------------------------------------------------------ drawing

    public void renderStars(Gfx g, int w, int h, float a) {
        for (int i = 0; i < STARS; i++) {
            float tw = 0.25f + 0.75f * (0.5f + 0.5f * (float) Math.sin(time * (0.6f + ss[i]) + sp[i]));
            int px = (int) (sx[i] * w), py = (int) (sy[i] * h);
            int c = Ui.a(Theme.alpha(0xFFFFFFFF, 0.55f * tw * a * (ss[i] > 1.6f ? 1 : 0.6f)));
            if ((c >>> 24) < 4) continue;
            g.fill(px, py, px + 1, py + 1, c);
            if (ss[i] > 1.75f && tw > 0.8f) Ui.glow(g, px, py, 7, Theme.alpha(0xFFFFFFFF, 0.25f * tw * a));
        }
    }

    public void renderAurora(Gfx g, int w, int h, float a) {
        float t = time;
        int big = (int) (Math.max(w, h) * 0.9f);
        Ui.glow(g, (int) (w * (0.25 + 0.12 * Math.sin(t * 0.07))), (int) (h * (0.30 + 0.10 * Math.cos(t * 0.05))), big, Theme.alpha(Theme.ACCENT, 0.16f * a));
        Ui.glow(g, (int) (w * (0.78 + 0.10 * Math.cos(t * 0.06))), (int) (h * (0.72 + 0.12 * Math.sin(t * 0.045))), big, Theme.alpha(Theme.ACCENT2, 0.12f * a));
        Ui.glow(g, (int) (w * (0.55 + 0.25 * Math.sin(t * 0.03))), (int) (h * (0.15 + 0.08 * Math.sin(t * 0.08))), big / 2, Theme.alpha(0xFFFFFFFF, 0.035f * a));
    }

    public void render(Gfx g, int w, int h, float a) {
        if (NmConfig.get().constellations) renderLines(g, w, h, a);
        for (int i = 0; i < n; i++) {
            int px = (int) (x[i] * w), py = (int) (y[i] * h);
            float tw = 0.45f + 0.55f * (0.5f + 0.5f * (float) Math.sin(time * (1.2f + speed[i] * 40) + phase[i]));
            float edge = edge(i);
            float al = tw * edge * a;
            if (al <= 0.02f) continue;
            int c = tint[i] < 0.45f ? Theme.ACCENT2 : tint[i] < 0.8f ? Theme.ACCENT : 0xFFFFFFFF;
            int s = (int) size[i];
            Ui.glow(g, px, py, (int) (size[i] * 7), Theme.alpha(c, 0.30f * al));
            if (s >= 3) Ui.circle(g, px, py, s / 2, Theme.alpha(0xFFFFFFFF, 0.85f * al));
            else g.fill(px, py, px + 1, py + 1, Ui.a(Theme.alpha(0xFFFFFFFF, 0.9f * al)));
        }
        if (shootT >= 0) {
            float hx = shootX * w - shootT * w * 0.35f, hy = shootY * h + shootT * h * 0.18f;
            for (int k = 0; k < 22; k++) {
                float a2 = (1 - k / 22f) * (1 - shootT) * a;
                int px = (int) (hx + k * 3.4f), py = (int) (hy - k * 1.6f);
                g.fill(px, py, px + 2, py + 1, Ui.a(Theme.alpha(0xFFFFFFFF, a2 * 0.8f)));
            }
            Ui.glow(g, (int) hx, (int) hy, 14, Theme.alpha(Theme.ACCENT2, 0.6f * (1 - shootT) * a));
        }
    }

    private float edge(int i) { return Math.max(0, Math.min(1, Math.min((1.02f - y[i]) * 6, (y[i] + 0.05f) * 6))); }

    /** Faint lines between motes that drift close to each other. */
    private void renderLines(Gfx g, int w, int h, float a) {
        float max = 64, max2 = max * max;
        int drawn = 0;
        for (int i = 0; i < n && drawn < 180; i++) {
            float ax = x[i] * w, ay = y[i] * h;
            for (int j = i + 1; j < n; j++) {
                float dx = x[j] * w - ax, dy = y[j] * h - ay;
                float d2 = dx * dx + dy * dy;
                if (d2 > max2) continue;
                float f = 1 - (float) Math.sqrt(d2) / max;
                float al = f * f * 0.22f * a * Math.min(edge(i), edge(j));
                if (al < 0.02f) continue;
                line(g, ax, ay, ax + dx, ay + dy, Theme.alpha(tint[i] < 0.5f ? Theme.ACCENT2 : Theme.ACCENT, al));
                if (++drawn >= 180) break;
            }
        }
    }

    static void line(Gfx g, float x0, float y0, float x1, float y1, int color) {
        float dx = x1 - x0, dy = y1 - y0;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len < 1) return;
        int c = Ui.a(color);
        if ((c >>> 24) < 3) return;
        g.push();
        g.translate(x0, y0);
        g.rotate((float) Math.atan2(dy, dx));
        g.fill(0, 0, Math.round(len), 1, c);
        g.pop();
    }

    /** Foreground effects (sparks, ripples, trail), drawn above the menu panel. */
    public void renderFx(Gfx g, float a) {
        for (int i = 0; i < RIPPLES; i++) {
            if (rt[i] < 0) continue;
            float t = Ui.easeOutCubic(rt[i]);
            float s = 0.3f + t * 1.6f;
            g.push();
            g.translate(rx[i], ry[i]);
            g.scale(s, s);
            Ui.ring(g, 0, 0, 10, Theme.alpha(rc[i], 0.55f * (1 - rt[i]) * a));
            g.pop();
        }
        for (int i = 0; i < SPARKS; i++) {
            if (klife[i] <= 0) continue;
            float f = klife[i] / kmax[i];
            float al = Math.min(1, f * 1.6f) * a;
            int px = (int) kx[i], py = (int) ky[i];
            Ui.glow(g, px, py, (int) (ksize[i] * 6 * (0.6f + 0.4f * f)), Theme.alpha(kcol[i], 0.45f * al));
            g.fill(px, py, px + 1, py + 1, Ui.a(Theme.alpha(0xFFFFFFFF, 0.9f * al)));
        }
    }
}
