package dev.nightmatica.io;

import dev.nightmatica.compat.Nbts;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

/**
 * Keeps entity NBT in the clip's convention - Pos and block_pos relative to the clip's minimum corner,
 * no UUIDs - whatever format it came from. Duplicate UUIDs are the classic reason FAWE / vanilla refuse
 * to spawn pasted entities, and an absolute block_pos makes item frames and paintings vanish.
 */
public final class EntityFix {
    private EntityFix() {}

    /** Block a hanging entity is attached to, or null. Stored as block_pos since 1.21.5, as TileX/Y/Z before. */
    public static int[] blockPos(CompoundTag t) {
        int[] bp = Nbts.getIntArray(t, "block_pos", null);
        if (bp != null && bp.length == 3) return bp;
        if (t.contains("TileX")) return new int[]{Nbts.getIntOr(t, "TileX", 0), Nbts.getIntOr(t, "TileY", 0), Nbts.getIntOr(t, "TileZ", 0)};
        return null;
    }

    /** Writes it the way this Minecraft version expects. */
    public static void setBlockPos(CompoundTag t, int x, int y, int z) {
        //#if MC >= 12105
        t.put("block_pos", new IntArrayTag(new int[]{x, y, z}));
        t.remove("TileX"); t.remove("TileY"); t.remove("TileZ");
        //#else
        t.putInt("TileX", x); t.putInt("TileY", y); t.putInt("TileZ", z);
        t.remove("block_pos");
        //#endif
    }

    /** Shifts Pos (and block_pos / TileX..Z) by -min, recursively for passengers. */
    public static void shift(CompoundTag t, double mx, double my, double mz) {
        ListTag pos = Nbts.getListOrEmpty(t, "Pos");
        if (pos.size() == 3) {
            ListTag p = new ListTag();
            p.add(DoubleTag.valueOf(Nbts.getDoubleOr(pos, 0, 0) - mx));
            p.add(DoubleTag.valueOf(Nbts.getDoubleOr(pos, 1, 0) - my));
            p.add(DoubleTag.valueOf(Nbts.getDoubleOr(pos, 2, 0) - mz));
            t.put("Pos", p);
        }
        int[] bp = blockPos(t);
        if (bp != null) setBlockPos(t, bp[0] - (int) Math.floor(mx), bp[1] - (int) Math.floor(my), bp[2] - (int) Math.floor(mz));
        for (Tag pt : Nbts.getListOrEmpty(t, "Passengers")) if (pt instanceof CompoundTag pc) shift(pc, mx, my, mz);
    }

    /**
     * Pos inside [0, size] (FAWE rejects schematics with negative entity positions). Entities up to 2 blocks
     * outside are clamped onto the border, anything further out is dropped (returns null). Returns a copy.
     */
    public static CompoundTag fitInside(CompoundTag t, int sx, int sy, int sz) {
        ListTag pos = Nbts.getListOrEmpty(t, "Pos");
        if (pos.size() != 3) return null;
        double[] p = {Nbts.getDoubleOr(pos, 0, 0), Nbts.getDoubleOr(pos, 1, 0), Nbts.getDoubleOr(pos, 2, 0)};
        int[] s = {sx, sy, sz};
        for (int i = 0; i < 3; i++) {
            if (Double.isNaN(p[i]) || p[i] < -2 || p[i] > s[i] + 2) return null;
            p[i] = Math.max(0, Math.min(s[i], p[i]));
        }
        CompoundTag c = t.copy();
        ListTag np = new ListTag();
        for (double d : p) np.add(DoubleTag.valueOf(d));
        c.put("Pos", np);
        return c;
    }

    /**
     * Final clean-up after reading: drops UUIDs, uses this version's spelling of block_pos, and repairs a
     * block_pos that clearly is not relative to this clip (it is then rebuilt from Pos).
     */
    public static CompoundTag normalize(CompoundTag t, int sx, int sy, int sz) {
        t.remove("UUID");
        t.remove("UUIDMost");
        t.remove("UUIDLeast");
        int[] bp = blockPos(t);
        if (bp != null) setBlockPos(t, bp[0], bp[1], bp[2]);
        ListTag pos = Nbts.getListOrEmpty(t, "Pos");
        if (bp != null && pos.size() == 3) {
            boolean inside = bp[0] >= -2 && bp[1] >= -2 && bp[2] >= -2 && bp[0] <= sx + 2 && bp[1] <= sy + 2 && bp[2] <= sz + 2;
            if (!inside) {
                setBlockPos(t, (int) Math.floor(Nbts.getDoubleOr(pos, 0, 0)),
                        (int) Math.floor(Nbts.getDoubleOr(pos, 1, 0)), (int) Math.floor(Nbts.getDoubleOr(pos, 2, 0)));
            }
        }
        for (Tag pt : Nbts.getListOrEmpty(t, "Passengers")) if (pt instanceof CompoundTag pc) normalize(pc, sx, sy, sz);
        return t;
    }
}
