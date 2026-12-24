package dev.nightmatica.compat;

import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

import java.util.Set;

/** NBT getters with defaults. Minecraft changed its own ones in 1.21.5, these work the same everywhere. */
public final class Nbts {
    private Nbts() {}

    public static Set<String> keySet(CompoundTag t) {
        //#if MC >= 12105
        return t.keySet();
        //#else
        return t.getAllKeys();
        //#endif
    }

    public static String asString(Tag t, String def) {
        if (!(t instanceof StringTag s)) return def;
        //#if MC >= 12105
        return s.value();
        //#else
        return s.getAsString();
        //#endif
    }

    private static double num(Tag t, double def) {
        if (!(t instanceof NumericTag n)) return def;
        //#if MC >= 12105
        return n.doubleValue();
        //#else
        return n.getAsDouble();
        //#endif
    }

    private static long whole(Tag t, long def) {
        if (!(t instanceof NumericTag n)) return def;
        //#if MC >= 12105
        return n.longValue();
        //#else
        return n.getAsLong();
        //#endif
    }

    private static Tag at(ListTag l, int i) { return i >= 0 && i < l.size() ? l.get(i) : null; }

    public static ListTag getListOrEmpty(CompoundTag t, String k) { return t.get(k) instanceof ListTag l ? l : new ListTag(); }
    public static CompoundTag getCompoundOrEmpty(CompoundTag t, String k) { return t.get(k) instanceof CompoundTag c ? c : new CompoundTag(); }
    public static CompoundTag getCompoundOrEmpty(ListTag t, int i) { return at(t, i) instanceof CompoundTag c ? c : new CompoundTag(); }
    public static String getStringOr(CompoundTag t, String k, String def) { return asString(t.get(k), def); }
    public static int getIntOr(CompoundTag t, String k, int def) { return (int) whole(t.get(k), def); }
    public static long getLongOr(CompoundTag t, String k, long def) { return whole(t.get(k), def); }
    public static short getShortOr(CompoundTag t, String k, short def) { return (short) whole(t.get(k), def); }
    public static byte getByteOr(CompoundTag t, String k, byte def) { return (byte) whole(t.get(k), def); }
    public static boolean getBooleanOr(CompoundTag t, String k, boolean def) { return whole(t.get(k), def ? 1 : 0) != 0; }
    public static double getDoubleOr(ListTag t, int i, double def) { return num(at(t, i), def); }
    public static float getFloatOr(ListTag t, int i, float def) { return (float) num(at(t, i), def); }

    public static int[] getIntArray(CompoundTag t, String k, int[] def) { return t.get(k) instanceof IntArrayTag a ? a.getAsIntArray() : def; }
    public static long[] getLongArray(CompoundTag t, String k, long[] def) { return t.get(k) instanceof LongArrayTag a ? a.getAsLongArray() : def; }
    public static byte[] getByteArray(CompoundTag t, String k, byte[] def) { return t.get(k) instanceof ByteArrayTag a ? a.getAsByteArray() : def; }
}
