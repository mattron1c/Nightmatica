package dev.nightmatica.selection;

import dev.nightmatica.compat.MC;
import dev.nightmatica.Nightmatica;
import dev.nightmatica.util.Fmt;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** The current area selection (two corners, like WorldEdit's pos1 / pos2). Client-only, per session. */
public final class Selection {
    private Selection() {}

    public static BlockPos pos1, pos2;
    public static String dimension = "";

    public static boolean complete() { return pos1 != null && pos2 != null; }

    public static BlockPos min() {
        return new BlockPos(Math.min(pos1.getX(), pos2.getX()), Math.min(pos1.getY(), pos2.getY()), Math.min(pos1.getZ(), pos2.getZ()));
    }

    public static BlockPos max() {
        return new BlockPos(Math.max(pos1.getX(), pos2.getX()), Math.max(pos1.getY(), pos2.getY()), Math.max(pos1.getZ(), pos2.getZ()));
    }

    public static int sizeX() { return Math.abs(pos1.getX() - pos2.getX()) + 1; }
    public static int sizeY() { return Math.abs(pos1.getY() - pos2.getY()) + 1; }
    public static int sizeZ() { return Math.abs(pos1.getZ() - pos2.getZ()) + 1; }
    public static long volume() { return complete() ? (long) sizeX() * sizeY() * sizeZ() : 0; }

    public static long chunkCount() {
        if (!complete()) return 0;
        BlockPos a = min(), b = max();
        return (long) ((b.getX() >> 4) - (a.getX() >> 4) + 1) * ((b.getZ() >> 4) - (a.getZ() >> 4) + 1);
    }

    private static void touchDim() {
        Minecraft mc = Minecraft.getInstance();
        String d = mc.level == null ? "" : MC.dim(mc.level);
        if (!d.equals(dimension)) {
            if (!dimension.isEmpty()) { pos1 = null; pos2 = null; }
            dimension = d;
        }
    }

    public static void set1(BlockPos p, boolean announce) {
        touchDim();
        pos1 = clampY(p.immutable());
        if (announce) announce(1, pos1);
    }

    public static void set2(BlockPos p, boolean announce) {
        touchDim();
        pos2 = clampY(p.immutable());
        if (announce) announce(2, pos2);
    }

    private static BlockPos clampY(BlockPos p) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return p;
        int y = Math.max(MC.minY(mc.level), Math.min(MC.maxY(mc.level), p.getY()));
        return y == p.getY() ? p : new BlockPos(p.getX(), y, p.getZ());
    }

    private static void announce(int which, BlockPos p) {
        String s = "Position " + which + " set to " + p.getX() + ", " + p.getY() + ", " + p.getZ();
        if (complete()) s += "  (" + Fmt.dims(sizeX(), sizeY(), sizeZ()) + " = " + Fmt.num(volume()) + " blocks)";
        Nightmatica.msg(s, which == 1 ? 0xFF8FA3 : 0x8FC8FF);
    }

    public static void clear() { pos1 = null; pos2 = null; }

    /** Grows (n &gt; 0) or shrinks (n &lt; 0) the selection on one side. */
    public static void expand(Direction dir, int n) {
        if (!complete()) return;
        BlockPos a = min(), b = max();
        int ax = a.getX(), ay = a.getY(), az = a.getZ(), bx = b.getX(), by = b.getY(), bz = b.getZ();
        switch (dir) {
            case EAST -> bx += n;
            case WEST -> ax -= n;
            case SOUTH -> bz += n;
            case NORTH -> az -= n;
            case UP -> by += n;
            case DOWN -> ay -= n;
        }
        if (ax > bx || ay > by || az > bz) return;
        pos1 = clampY(new BlockPos(ax, ay, az));
        pos2 = clampY(new BlockPos(bx, by, bz));
    }

    public static void shift(Direction dir, int n) {
        if (!complete()) return;
        pos1 = clampY(pos1.relative(dir, n));
        pos2 = clampY(pos2.relative(dir, n));
    }

    /** Stretches the selection from the bottom to the top of the world. */
    public static void fullHeight() {
        Minecraft mc = Minecraft.getInstance();
        if (!complete() || mc.level == null) return;
        BlockPos a = min(), b = max();
        pos1 = new BlockPos(a.getX(), MC.minY(mc.level), a.getZ());
        pos2 = new BlockPos(b.getX(), MC.maxY(mc.level), b.getZ());
    }

    /** Snaps both corners outwards to chunk borders. */
    public static void snapChunks() {
        if (!complete()) return;
        BlockPos a = min(), b = max();
        pos1 = new BlockPos(a.getX() & ~15, a.getY(), a.getZ() & ~15);
        pos2 = new BlockPos(b.getX() | 15, b.getY(), b.getZ() | 15);
    }

    public static void set(BlockPos a, BlockPos b) {
        touchDim();
        pos1 = clampY(a);
        pos2 = clampY(b);
    }
}
