package dev.nightmatica.io;

import net.minecraft.nbt.Tag;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Minimal streaming NBT writer. Lets the writers emit the giant block arrays piece by piece
 * instead of building a multi-hundred-MB byte[] / long[] first. Smaller sub-trees (block entities,
 * entities) are written with Minecraft's own Tag classes.
 */
public final class NbtOut implements AutoCloseable {
    public static final int END = 0, BYTE = 1, SHORT = 2, INT = 3, LONG = 4, FLOAT = 5, DOUBLE = 6,
            BYTE_ARRAY = 7, STRING = 8, LIST = 9, COMPOUND = 10, INT_ARRAY = 11, LONG_ARRAY = 12;

    public final DataOutputStream out;

    public NbtOut(OutputStream os) {
        this.out = new DataOutputStream(new java.io.BufferedOutputStream(os, 1 << 16));
    }

    private void head(int type, String name) throws IOException {
        out.writeByte(type);
        out.writeUTF(name);
    }

    public void beginRoot(String name) throws IOException { head(COMPOUND, name); }
    public void beginCompound(String name) throws IOException { head(COMPOUND, name); }
    public void endCompound() throws IOException { out.writeByte(END); }

    public void writeByte(String n, int v) throws IOException { head(BYTE, n); out.writeByte(v); }
    public void writeShort(String n, int v) throws IOException { head(SHORT, n); out.writeShort(v); }
    public void writeInt(String n, int v) throws IOException { head(INT, n); out.writeInt(v); }
    public void writeLong(String n, long v) throws IOException { head(LONG, n); out.writeLong(v); }
    public void writeString(String n, String v) throws IOException { head(STRING, n); out.writeUTF(v); }

    public void writeIntArray(String n, int... v) throws IOException {
        head(INT_ARRAY, n);
        out.writeInt(v.length);
        for (int i : v) out.writeInt(i);
    }

    /** Starts a byte array whose bytes the caller then writes straight to {@link #out}. */
    public void beginByteArray(String n, int length) throws IOException { head(BYTE_ARRAY, n); out.writeInt(length); }

    /** Starts a long array whose longs the caller then writes straight to {@link #out}. */
    public void beginLongArray(String n, int length) throws IOException { head(LONG_ARRAY, n); out.writeInt(length); }

    public void beginList(String n, int elementType, int count) throws IOException {
        head(LIST, n);
        out.writeByte(count == 0 ? END : elementType);
        out.writeInt(count);
    }

    /** Writes a named Minecraft tag (any type). */
    public void writeTag(String name, Tag tag) throws IOException {
        head(tag.getId(), name);
        tag.write(out);
    }

    /** Writes an unnamed list element payload (the list header already fixed the type). */
    public void writeListElement(Tag tag) throws IOException { tag.write(out); }

    @Override
    public void close() throws IOException { out.close(); }

    public static int varIntSize(int v) {
        if ((v & ~0x7F) == 0) return 1;
        if ((v & ~0x3FFF) == 0) return 2;
        if ((v & ~0x1FFFFF) == 0) return 3;
        if ((v & ~0xFFFFFFF) == 0) return 4;
        return 5;
    }

    public static void writeVarInt(DataOutputStream o, int v) throws IOException {
        while ((v & ~0x7F) != 0) {
            o.writeByte((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        o.writeByte(v);
    }
}
