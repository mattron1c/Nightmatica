package dev.nightmatica.capture;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/**
 * Walks chunk NBT in place. Light, heightmaps, ticks, biomes and structures are skipped without creating
 * a single object, which is most of what makes reading thousands of chunks quick.
 */
final class ChunkNbt {
    static final int BYTE = 1, SHORT = 2, INT = 3, LONG = 4, FLOAT = 5, DOUBLE = 6, BYTES = 7, STRING = 8, LIST = 9, COMPOUND = 10, INTS = 11, LONGS = 12;

    final byte[] a;
    final int end;
    int p;

    /** Name of the entry {@link #next} stopped at, as a range of {@link #a}. */
    private int nameAt, nameLen;

    ChunkNbt(byte[] a, int len) { this.a = a; this.end = len; }

    /** Steps into the root compound. */
    void root() throws IOException {
        if (u1() != COMPOUND) throw new IOException("Not chunk data");
        int name = u2(); // not "p += u2()": that would drop the bytes u2 itself consumes
        p += name;
    }

    int u1() throws IOException {
        if (p >= end) throw new IOException("Unexpected end of chunk data");
        return a[p++] & 255;
    }
    int u2() throws IOException { return (u1() << 8) | u1(); }
    int i4() throws IOException { return (u2() << 16) | u2(); }
    long i8() throws IOException { return ((long) i4() << 32) | (i4() & 0xFFFFFFFFL); }

    /** Type of the next entry of the current compound (its name is in {@link #is}), 0 at the end. */
    int next() throws IOException {
        int t = u1();
        if (t == 0) return 0;
        nameLen = u2();
        nameAt = p;
        p += nameLen;
        return t;
    }

    boolean is(String name) {
        if (nameLen != name.length()) return false;
        for (int i = 0; i < nameLen; i++) if (a[nameAt + i] != (byte) name.charAt(i)) return false;
        return true;
    }

    String string() throws IOException {
        int n = u2();
        String s = new String(a, p, n, StandardCharsets.UTF_8);
        p += n;
        return s;
    }

    long[] longs() throws IOException {
        int n = i4();
        if (n < 0 || n > (end - p) / 8) throw new IOException("Bad long array");
        long[] out = new long[n];
        java.nio.ByteBuffer.wrap(a, p, n * 8).asLongBuffer().get(out);
        p += n * 8;
        return out;
    }

    void skip(int type) throws IOException {
        switch (type) {
            case BYTE -> p += 1;
            case SHORT -> p += 2;
            case INT, FLOAT -> p += 4;
            case LONG, DOUBLE -> p += 8;
            case BYTES -> { int n = i4(); p += n; }
            case STRING -> { int n = u2(); p += n; }
            case INTS -> { int n = i4(); p += n * 4; }
            case LONGS -> { int n = i4(); p += n * 8; }
            case LIST -> {
                int t = u1(), n = i4();
                for (int i = 0; i < n; i++) skip(t);
            }
            case COMPOUND -> { int t; while ((t = next()) != 0) skip(t); }
            default -> throw new IOException("Bad tag type " + type);
        }
        if (p < 0 || p > end) throw new IOException("Unexpected end of chunk data");
    }

    /** The compound payload in the given range as a normal tag. */
    CompoundTag compound(int from, int to) throws IOException {
        return CompoundTag.TYPE.load(new DataInputStream(new ByteArrayInputStream(a, from, to - from)), NbtAccounter.unlimitedHeap());
    }

    /** Reads a list of compounds. */
    void compounds(Consumer<CompoundTag> sink) throws IOException {
        int t = u1(), n = i4();
        for (int i = 0; i < n; i++) {
            int from = p;
            skip(t);
            if (t == COMPOUND) sink.accept(compound(from, p));
        }
    }
}
