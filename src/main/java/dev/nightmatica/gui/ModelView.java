package dev.nightmatica.gui;

import dev.nightmatica.compat.Gfx;
import dev.nightmatica.compat.MC;
import dev.nightmatica.compat.Tex;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Spinning 3D view of a {@link Model3D}. Frames are rasterised on a background thread (orthographic,
 * z-buffered, one pre-computed pixel stamp per face direction, soft lighting and block edges) at the
 * real screen pixel density, then uploaded into one dynamic texture.
 */
public final class ModelView {
    public float yaw = 0.75f, pitch = 0.5f, zoom = 1f;
    public boolean spin = true;
    private long lastInteract;
    private Tex.Live tex;
    private volatile int[] ready;
    private volatile int readyW, readyH;
    private volatile boolean busy;
    private Model3D shown;
    private float appear;
    private static int counter;

    private static ExecutorService exec;

    private static synchronized ExecutorService exec() {
        if (exec == null) exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Nightmatica-Render3D");
            t.setDaemon(true);
            return t;
        });
        return exec;
    }

    public void drag(double dx, double dy) {
        yaw += (float) dx * 0.013f;
        pitch = Math.max(-1.5f, Math.min(1.5f, pitch + (float) dy * 0.013f));
        lastInteract = System.currentTimeMillis();
    }

    public void zoom(double steps) {
        zoom = Math.max(0.4f, Math.min(6f, zoom * (float) Math.pow(1.15, steps)));
        lastInteract = System.currentTimeMillis();
    }

    public void reset() { yaw = 0.75f; pitch = 0.5f; zoom = 1f; }

    /** Draws the model (fading in when it changes) into the given GUI rectangle. */
    public void draw(Gfx g, int x, int y, int w, int h, Model3D m, float dt) {
        if (m == null || w < 4 || h < 4) return;
        if (m != shown) { shown = m; appear = 0; ready = null; }
        if (spin && System.currentTimeMillis() - lastInteract > 2500) yaw += dt * 0.5f * Math.max(0.25f, Anim.speed());
        int s = Math.max(1, Ui.scale());
        int W = w * s, H = h * s;
        while ((long) W * H > 720_000 && s > 1) { s--; W = w * s; H = h * s; }
        if (!busy) {
            busy = true;
            final float fy = yaw, fp = pitch, fz = zoom;
            final int fw = W, fh = H;
            exec().execute(() -> {
                try {
                    int[] buf = render(m, fy, fp, fz, fw, fh);
                    readyW = fw; readyH = fh;
                    ready = buf;
                } catch (Throwable t) {
                    dev.nightmatica.Nightmatica.LOG.warn("3D render failed", t);
                } finally {
                    busy = false;
                }
            });
        }
        int[] buf = ready;
        if (buf != null) {
            ready = null;
            upload(buf, readyW, readyH);
        }
        if (tex == null) return;
        appear = Math.min(1, appear + dt * 3f);
        float old = Ui.alpha;
        Ui.alpha *= Ui.easeOutCubic(appear);
        g.blit(tex.id, x, y, 0, 0, w, h, tex.w, tex.h, tex.w, tex.h, Ui.a(0xFFFFFFFF));
        Ui.alpha = old;
    }

    public boolean hasFrame() { return tex != null; }

    private void upload(int[] abgr, int w, int h) {
        if (tex == null || tex.w != w || tex.h != h) {
            close();
            tex = new Tex.Live(MC.id("model3d/" + (counter++)), w, h);
        }
        tex.upload(abgr);
    }

    public void close() {
        if (tex != null) tex.close();
        tex = null;
    }

    // ------------------------------------------------------------------ software rasteriser

    // face directions: normal and two tangents
    private static final int[][] N = {{-1, 0, 0}, {1, 0, 0}, {0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}};
    private static final int[][] U = {{0, 0, 1}, {0, 0, 1}, {1, 0, 0}, {1, 0, 0}, {1, 0, 0}, {1, 0, 0}};
    private static final int[][] V = {{0, 1, 0}, {0, 1, 0}, {0, 0, 1}, {0, 0, 1}, {0, 1, 0}, {0, 1, 0}};
    private static final float[] LIGHT = norm(0.45f, 0.85f, 0.3f);

    private static float[] norm(float x, float y, float z) {
        float l = (float) Math.sqrt(x * x + y * y + z * z);
        return new float[]{x / l, y / l, z / l};
    }

    /** Returns ABGR pixels (NativeImage layout), transparent where nothing was drawn. */
    static int[] render(Model3D m, float yaw, float pitch, float zoom, int W, int H) {
        int[] out = new int[W * H];
        float[] zb = new float[W * H];
        java.util.Arrays.fill(zb, -Float.MAX_VALUE);
        float cyw = (float) Math.cos(yaw), syw = (float) Math.sin(yaw), cp = (float) Math.cos(pitch), sp = (float) Math.sin(pitch);
        float diag = (float) Math.sqrt((double) m.gx * m.gx + (double) m.gy * m.gy + (double) m.gz * m.gz);
        float k = Math.min(W, H) / Math.max(1f, diag) * zoom * 0.98f;
        float hw = W / 2f, hh = H / 2f;

        // per face direction: visibility, depth offset, stamp of pixel offsets and shade
        boolean[] vis = new boolean[6];
        float[] dz = new float[6];
        int[][] stampX = new int[6][], stampY = new int[6][];
        boolean[][] stampEdge = new boolean[6][];
        float[] shade = new float[6];
        boolean edges = k >= 4.5f;
        for (int f = 0; f < 6; f++) {
            float[] n = rot(N[f][0], N[f][1], N[f][2], cyw, syw, cp, sp);
            vis[f] = n[2] > 0.02f;
            if (!vis[f]) continue;
            dz[f] = n[2] * 0.5f;
            shade[f] = 0.5f + 0.5f * Math.max(0, N[f][0] * LIGHT[0] + N[f][1] * LIGHT[1] + N[f][2] * LIGHT[2]);
            // projected corners (pixels, y down) of the face quad around the voxel centre
            float[] cxs = new float[4], cys = new float[4];
            int[][] sg = {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}};
            for (int c = 0; c < 4; c++) {
                float lx = 0.5f * (N[f][0] + sg[c][0] * U[f][0] + sg[c][1] * V[f][0]);
                float ly = 0.5f * (N[f][1] + sg[c][0] * U[f][1] + sg[c][1] * V[f][1]);
                float lz = 0.5f * (N[f][2] + sg[c][0] * U[f][2] + sg[c][1] * V[f][2]);
                float[] r = rot(lx, ly, lz, cyw, syw, cp, sp);
                cxs[c] = r[0] * k;
                cys[c] = -r[1] * k;
            }
            int x0 = (int) Math.floor(min4(cxs)) - 1, x1 = (int) Math.ceil(max4(cxs)) + 1;
            int y0 = (int) Math.floor(min4(cys)) - 1, y1 = (int) Math.ceil(max4(cys)) + 1;
            // orientation of the polygon
            float area = 0;
            for (int c = 0; c < 4; c++) { int d = (c + 1) & 3; area += cxs[c] * cys[d] - cxs[d] * cys[c]; }
            float sgn = area >= 0 ? 1 : -1;
            int cap = (x1 - x0 + 1) * (y1 - y0 + 1);
            int[] sx = new int[cap], sy = new int[cap];
            boolean[] se = new boolean[cap];
            int cnt = 0;
            for (int py = y0; py <= y1; py++) {
                for (int px = x0; px <= x1; px++) {
                    float minD = Float.MAX_VALUE;
                    for (int c = 0; c < 4; c++) {
                        int d = (c + 1) & 3;
                        float ex = cxs[d] - cxs[c], ey = cys[d] - cys[c];
                        float len = (float) Math.sqrt(ex * ex + ey * ey);
                        if (len < 1e-4f) continue;
                        float dist = sgn * (ex * (py - cys[c]) - ey * (px - cxs[c])) / len;
                        minD = Math.min(minD, dist);
                    }
                    if (minD >= -0.55f) {
                        sx[cnt] = px; sy[cnt] = py;
                        se[cnt] = edges && minD < 0.9f;
                        cnt++;
                    }
                }
            }
            stampX[f] = java.util.Arrays.copyOf(sx, cnt);
            stampY[f] = java.util.Arrays.copyOf(sy, cnt);
            stampEdge[f] = java.util.Arrays.copyOf(se, cnt);
        }

        float ox = m.gx / 2f, oy = m.gy / 2f, oz = m.gz / 2f;
        float invGy = 1f / Math.max(1, m.gy - 1);
        for (int i = 0; i < m.count; i++) {
            int mask = m.faces[i];
            float lx = m.px[i] + 0.5f - ox, ly = m.py[i] + 0.5f - oy, lz = m.pz[i] + 0.5f - oz;
            // inline rotation
            float x1 = cyw * lx + syw * lz, z1 = -syw * lx + cyw * lz;
            float y2 = cp * ly - sp * z1, z2 = sp * ly + cp * z1;
            int cx = (int) (hw + x1 * k), cy = (int) (hh - y2 * k);
            if (cx < -k * 2 || cy < -k * 2 || cx > W + k * 2 || cy > H + k * 2) continue;
            int col = m.color[i];
            float hgt = 0.88f + 0.12f * (m.py[i] * invGy);
            int r0 = (col >> 16) & 255, g0 = (col >> 8) & 255, b0 = col & 255;
            for (int f = 0; f < 6; f++) {
                if ((mask & (1 << f)) == 0 || !vis[f]) continue;
                float d = z2 + dz[f];
                float sh = shade[f] * hgt;
                int c1 = abgr(r0, g0, b0, sh), c2 = edges ? abgr(r0, g0, b0, sh * 0.78f) : c1;
                int[] sx = stampX[f], sy = stampY[f];
                boolean[] se = stampEdge[f];
                for (int s = 0; s < sx.length; s++) {
                    int x = cx + sx[s], y = cy + sy[s];
                    if (x < 0 || y < 0 || x >= W || y >= H) continue;
                    int idx = y * W + x;
                    if (d > zb[idx]) {
                        zb[idx] = d;
                        out[idx] = se[s] ? c2 : c1;
                    }
                }
            }
        }
        return out;
    }

    private static int abgr(int r, int g, int b, float v) {
        int rr = Math.min(255, (int) (r * v)), gg = Math.min(255, (int) (g * v)), bb = Math.min(255, (int) (b * v));
        return 0xFF000000 | (bb << 16) | (gg << 8) | rr;
    }

    private static float[] rot(float x, float y, float z, float cyw, float syw, float cp, float sp) {
        float x1 = cyw * x + syw * z, z1 = -syw * x + cyw * z;
        return new float[]{x1, cp * y - sp * z1, sp * y + cp * z1};
    }

    private static float min4(float[] a) { return Math.min(Math.min(a[0], a[1]), Math.min(a[2], a[3])); }
    private static float max4(float[] a) { return Math.max(Math.max(a[0], a[1]), Math.max(a[2], a[3])); }
}
