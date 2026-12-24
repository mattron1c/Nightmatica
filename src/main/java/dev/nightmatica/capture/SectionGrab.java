package dev.nightmatica.capture;

import dev.nightmatica.schematic.BlockPalette;
import dev.nightmatica.schematic.Clip;
import dev.nightmatica.schematic.Section;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;

import java.util.IdentityHashMap;

/** Turns a copied world section into a clip section (runs on worker threads). */
public final class SectionGrab {
    private SectionGrab() {}

    private static final ThreadLocal<char[]> BUF = ThreadLocal.withInitial(() -> new char[Section.VOLUME]);
    private static final ThreadLocal<int[]> SCRATCH = ThreadLocal.withInitial(Section::newScratch);

    /**
     * @param states copy of the world section's states (owned by the caller, safe to read off-thread)
     * @param wx wy wz world coordinates of the section's minimum corner
     * @param min max selection bounds (inclusive); blocks outside become air
     */
    public static Section convert(PalettedContainer<BlockState> states, int wx, int wy, int wz, BlockPos min, BlockPos max, BlockPalette palette) {
        char[] buf = BUF.get();
        IdentityHashMap<BlockState, Integer> local = new IdentityHashMap<>();
        int x0 = Math.max(0, min.getX() - wx), x1 = Math.min(15, max.getX() - wx);
        int y0 = Math.max(0, min.getY() - wy), y1 = Math.min(15, max.getY() - wy);
        int z0 = Math.max(0, min.getZ() - wz), z1 = Math.min(15, max.getZ() - wz);
        boolean full = x0 == 0 && y0 == 0 && z0 == 0 && x1 == 15 && y1 == 15 && z1 == 15;
        if (!full) java.util.Arrays.fill(buf, (char) 0);
        BlockState lastState = null;
        int lastId = 0;
        for (int y = y0; y <= y1; y++) {
            for (int z = z0; z <= z1; z++) {
                int base = (y << 8) | (z << 4);
                for (int x = x0; x <= x1; x++) {
                    BlockState s = states.get(x, y, z);
                    int id;
                    if (s == lastState) id = lastId;
                    else {
                        Integer c = local.get(s);
                        if (c == null) { c = palette.idOf(s); local.put(s, c); }
                        id = c;
                        lastState = s;
                        lastId = id;
                    }
                    buf[base | x] = (char) id;
                }
            }
        }
        return Section.pack(buf, SCRATCH.get());
    }

    /**
     * A section in Minecraft's saved form (palette + packed indices), cut to the selection.
     * @return null when it is nothing but air
     */
    static Section fromVanilla(int[] palette, long[] data, int wx, int wy, int wz, BlockPos min, BlockPos max) throws java.io.IOException {
        boolean air = true;
        for (int p : palette) if (p != 0) { air = false; break; }
        if (air) return null;
        Section s = Section.ofPacked(palette, data);
        if (s == null) throw new java.io.IOException("Unexpected section layout (" + palette.length + " states)");
        int x0 = Math.max(0, min.getX() - wx), x1 = Math.min(15, max.getX() - wx);
        int y0 = Math.max(0, min.getY() - wy), y1 = Math.min(15, max.getY() - wy);
        int z0 = Math.max(0, min.getZ() - wz), z1 = Math.min(15, max.getZ() - wz);
        if (x0 == 0 && y0 == 0 && z0 == 0 && x1 == 15 && y1 == 15 && z1 == 15) return s;
        char[] buf = BUF.get();
        java.util.Arrays.fill(buf, (char) 0);
        for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) {
            int base = (y << 8) | (z << 4);
            for (int x = x0; x <= x1; x++) buf[base | x] = (char) s.get(base | x);
        }
        return Section.pack(buf, SCRATCH.get());
    }

    /** Index of the clip section that matches world section (sx, sy, sz) for a clip aligned on {@code min}. */
    public static int clipIndex(Clip clip, BlockPos min, int sx, int sy, int sz) {
        int gx = sx - (min.getX() >> 4), gy = sy - (min.getY() >> 4), gz = sz - (min.getZ() >> 4);
        if (gx < 0 || gy < 0 || gz < 0 || gx >= clip.secX || gy >= clip.secY || gz >= clip.secZ) return -1;
        return clip.sectionIndex(gx, gy, gz);
    }

    /** A clip whose grid lines up with world sections, for the box min..max. */
    public static Clip alignedClip(BlockPos min, BlockPos max) {
        return new Clip(max.getX() - min.getX() + 1, max.getY() - min.getY() + 1, max.getZ() - min.getZ() + 1,
                min.getX() & 15, min.getY() & 15, min.getZ() & 15, new BlockPalette());
    }
}
