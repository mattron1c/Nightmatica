package dev.nightmatica.gui;

import dev.nightmatica.Actions;
import dev.nightmatica.NmConfig;
import dev.nightmatica.Nightmatica;
import dev.nightmatica.io.Formats;
import dev.nightmatica.io.Progress;
import dev.nightmatica.schematic.Clip;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A small voxel model of a schematic for the 3D preview: the clip is sampled down to at most ~96 cells per
 * side, coloured with map colours, and only the surface voxels (with their exposed faces) are kept.
 * A 1000x300x1000 map becomes a few tens of thousands of faces - cheap to spin on the CPU.
 */
public final class Model3D {
    public final int gx, gy, gz, step;
    final short[] px, py, pz;
    final byte[] faces; // bit f set = face f exposed; 0 -X, 1 +X, 2 -Y, 3 +Y, 4 -Z, 5 +Z
    final int[] color;  // ARGB
    public final int count;

    private Model3D(int gx, int gy, int gz, int step, short[] px, short[] py, short[] pz, byte[] faces, int[] color, int count) {
        this.gx = gx; this.gy = gy; this.gz = gz; this.step = step;
        this.px = px; this.py = py; this.pz = pz; this.faces = faces; this.color = color; this.count = count;
    }

    public static final int MAX_SIDE = 96;
    private static final long MAX_CELLS = 1_500_000;

    // ------------------------------------------------------------------ building

    public static Model3D build(Clip c) {
        int maxDim = Math.max(c.sizeX, Math.max(c.sizeY, c.sizeZ));
        int step = Math.max(1, (maxDim + MAX_SIDE - 1) / MAX_SIDE);
        while ((long) ceil(c.sizeX, step) * ceil(c.sizeY, step) * ceil(c.sizeZ, step) > MAX_CELLS) step++;
        int gx = ceil(c.sizeX, step), gy = ceil(c.sizeY, step), gz = ceil(c.sizeZ, step);

        // colour per palette id
        int pn = c.palette.size();
        int[] pal = new int[pn];
        for (int i = 0; i < pn; i++) pal[i] = colorOf(c.palette.get(i));

        int[] grid = new int[gx * gy * gz];
        int[] xs = samples(step, 3), zs = samples(step, 3), ys = samples(step, 6);
        for (int cy = gy - 1; cy >= 0; cy--) {
            for (int cz = 0; cz < gz; cz++) {
                for (int cx = 0; cx < gx; cx++) {
                    int found = 0;
                    // topmost coloured block in the cell wins (what you would see from above)
                    outer:
                    for (int yi = ys.length - 1; yi >= 0; yi--) {
                        int y = cy * step + ys[yi];
                        if (y >= c.sizeY) continue;
                        for (int zo : zs) {
                            int z = cz * step + zo;
                            if (z >= c.sizeZ) continue;
                            for (int xo : xs) {
                                int x = cx * step + xo;
                                if (x >= c.sizeX) continue;
                                int id = c.get(x, y, z);
                                if (id >= 0 && id < pn && pal[id] != 0) { found = pal[id]; break outer; }
                            }
                        }
                    }
                    if (found != 0) {
                        // a little per-voxel variation reads as texture
                        int h = (cx * 73856093) ^ (cy * 19349663) ^ (cz * 83492791);
                        float v = 0.94f + ((h >>> 8) & 15) / 15f * 0.1f;
                        grid[(cy * gz + cz) * gx + cx] = 0xFF000000 | (scale(found, v) & 0xFFFFFF);
                    }
                }
            }
        }
        // surface extraction
        int n = 0;
        for (int i = 0; i < grid.length; i++) if (grid[i] != 0) n++;
        short[] px = new short[n], py = new short[n], pz = new short[n];
        byte[] faces = new byte[n];
        int[] col = new int[n];
        int k = 0;
        for (int y = 0; y < gy; y++) for (int z = 0; z < gz; z++) for (int x = 0; x < gx; x++) {
            int c0 = grid[(y * gz + z) * gx + x];
            if (c0 == 0) continue;
            int m = 0;
            if (x == 0 || grid[(y * gz + z) * gx + x - 1] == 0) m |= 1;
            if (x == gx - 1 || grid[(y * gz + z) * gx + x + 1] == 0) m |= 2;
            if (y == 0 || grid[((y - 1) * gz + z) * gx + x] == 0) m |= 4;
            if (y == gy - 1 || grid[((y + 1) * gz + z) * gx + x] == 0) m |= 8;
            if (z == 0 || grid[(y * gz + z - 1) * gx + x] == 0) m |= 16;
            if (z == gz - 1 || grid[(y * gz + z + 1) * gx + x] == 0) m |= 32;
            if (m == 0) continue;
            px[k] = (short) x; py[k] = (short) y; pz[k] = (short) z;
            faces[k] = (byte) m;
            col[k] = c0;
            k++;
        }
        return new Model3D(gx, gy, gz, step, px, py, pz, faces, col, k);
    }

    private static int ceil(int a, int b) { return Math.max(1, (a + b - 1) / b); }

    /** Up to {@code max} evenly spread offsets inside a cell of the given size. */
    private static int[] samples(int step, int max) {
        int n = Math.min(step, max);
        int[] out = new int[n];
        for (int i = 0; i < n; i++) out[i] = n == 1 ? step / 2 : (int) ((i + 0.5f) * step / n);
        return out;
    }

    private static int scale(int argb, float v) {
        int r = Math.min(255, (int) (((argb >> 16) & 255) * v)), g = Math.min(255, (int) (((argb >> 8) & 255) * v)), b = Math.min(255, (int) ((argb & 255) * v));
        return (argb & 0xFF000000) | (r << 16) | (g << 8) | b;
    }

    public static int colorOf(BlockState s) {
        try {
            if (s == null || s.isAir()) return 0;
            MapColor m = s.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (m == null || m == MapColor.NONE || m.col == 0) {
                // glass, torches, rails...: glass gets a pale tint, the rest is too small to matter
                String id = s.getBlock().getDescriptionId();
                return id.contains("glass") ? 0xFFC9E4EE : 0;
            }
            return 0xFF000000 | m.col;
        } catch (Throwable t) {
            return 0xFF8A8A8A;
        }
    }

    // ------------------------------------------------------------------ async cache

    public enum Status { READY, BUILDING, TOO_BIG, FAILED, NONE }

    private static final Map<String, Model3D> CACHE = new LinkedHashMap<>(8, 0.75f, true);
    private static final Map<String, Boolean> BUILDING = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> FAILED = new ConcurrentHashMap<>();
    private static final long AUTO_BYTES = 48L << 20;
    private static ExecutorService exec;

    private static synchronized ExecutorService exec() {
        if (exec == null) exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Nightmatica-Preview3D");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 2);
            return t;
        });
        return exec;
    }

    private static String key(Path p, long modified) { return p.toAbsolutePath().normalize() + "|" + modified; }

    public static synchronized Model3D cached(Path p, long modified) { return CACHE.get(key(p, modified)); }

    /** Current status; starts a build when the file is small enough (or {@code force}). */
    public static Status request(Path p, long modified, long size, boolean force) {
        String k = key(p, modified);
        synchronized (Model3D.class) { if (CACHE.containsKey(k)) return Status.READY; }
        if (BUILDING.containsKey(k)) return Status.BUILDING;
        if (FAILED.containsKey(k) && !force) return Status.FAILED;
        // a schematic that is loaded already needs no second read
        var pl = Actions.edited ? null : Actions.placement;
        Clip loaded = pl != null && pl.file != null && pl.file.toAbsolutePath().normalize().equals(p.toAbsolutePath().normalize()) ? pl.clip : null;
        if (loaded == null && size > AUTO_BYTES && !force) return Status.TOO_BIG;
        BUILDING.put(k, true);
        FAILED.remove(k);
        exec().execute(() -> {
            try {
                Clip c = loaded;
                if (c == null) {
                    if (!Files.isRegularFile(p)) throw new java.io.IOException("missing");
                    c = Formats.read(p, Progress.NONE, Nightmatica.pool(), NmConfig.get().threads());
                }
                Model3D m = build(c);
                synchronized (Model3D.class) {
                    CACHE.put(k, m);
                    while (CACHE.size() > 8) { var it = CACHE.keySet().iterator(); it.next(); it.remove(); }
                }
            } catch (Throwable t) {
                Nightmatica.LOG.warn("3D preview of {} failed", p, t);
                FAILED.put(k, true);
            } finally {
                BUILDING.remove(k);
            }
        });
        return Status.BUILDING;
    }
}
