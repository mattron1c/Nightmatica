package dev.nightmatica.schematic;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * One 16x16x16 block of a schematic. Stored like vanilla chunk sections: a small local palette of
 * global palette ids plus a bit-packed index array (no value spans two longs). A section made of a
 * single state (air above a map, stone below it) is just one int, which is what keeps captures of
 * huge areas small in memory.
 *
 * Index order inside a section is (y << 8) | (z << 4) | x.
 */
public final class Section {
    public static final int VOLUME = 4096;
    public static final Section AIR = new Section(0, null, null, 0);

    private final int uniform;      // valid when bits == 0
    private final int[] palette;    // local -> global id
    private final long[] data;
    private final int bits;
    private final int perLong;
    private final long mask;

    private Section(int uniform, int[] palette, long[] data, int bits) {
        this.uniform = uniform;
        this.palette = palette;
        this.data = data;
        this.bits = bits;
        this.perLong = bits == 0 ? 0 : 64 / bits;
        this.mask = bits == 0 ? 0 : (1L << bits) - 1;
    }

    public static Section uniform(int id) {
        return id == 0 ? AIR : new Section(id, null, null, 0);
    }

    /** Packs 4096 global ids. {@code scratch} must be an int[65536]-sized lookup filled with -1 (it is restored before returning). */
    public static Section pack(char[] ids, int[] scratch) {
        int first = ids[0];
        boolean same = true;
        for (int i = 1; i < VOLUME; i++) {
            if (ids[i] != first) { same = false; break; }
        }
        if (same) return uniform(first);
        int[] pal = new int[16];
        int n = 0;
        for (int i = 0; i < VOLUME; i++) {
            int g = ids[i];
            if (scratch[g] < 0) {
                if (n == pal.length) pal = java.util.Arrays.copyOf(pal, n * 2);
                scratch[g] = n;
                pal[n++] = g;
            }
        }
        int bits = Math.max(1, 32 - Integer.numberOfLeadingZeros(n - 1));
        int per = 64 / bits;
        long[] data = new long[(VOLUME + per - 1) / per];
        for (int i = 0; i < VOLUME; i++) {
            int local = scratch[ids[i]];
            data[i / per] |= ((long) local) << ((i % per) * bits);
        }
        for (int i = 0; i < n; i++) scratch[pal[i]] = -1;
        return new Section(0, java.util.Arrays.copyOf(pal, n), data, bits);
    }

    /**
     * Wraps data that already has this layout, as Minecraft saves it. The index width follows from the
     * array length; returns null when the two do not fit together. Small palettes are packed tighter.
     */
    public static Section ofPacked(int[] palette, long[] data) {
        int n = palette.length;
        if (n == 1) return uniform(palette[0]);
        if (data == null) return null;
        int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(n - 1));
        int per = 64 / bits;
        if (data.length != (VOLUME + per - 1) / per) return null;
        // a palette index past the end would crash much later, so check once here
        if ((1 << bits) != n) {
            long m = (1L << bits) - 1;
            for (int i = 0, k = 0; k < data.length; k++) {
                long w = data[k];
                for (int j = 0; j < per && i < VOLUME; j++, i++, w >>>= bits) if ((int) (w & m) >= n) return null;
            }
        }
        if (n > 8) return new Section(0, palette, data, bits);
        int nb = 32 - Integer.numberOfLeadingZeros(n - 1), np = 64 / nb;
        long[] out = new long[(VOLUME + np - 1) / np];
        for (int i = 0, k = 0; k < data.length; k++) {
            long w = data[k];
            for (int j = 0; j < per && i < VOLUME; j++, i++, w >>>= bits) out[i / np] |= (w & 15) << ((i % np) * nb);
        }
        return new Section(0, palette, out, nb);
    }

    public static int[] newScratch() {
        int[] s = new int[65536];
        java.util.Arrays.fill(s, -1);
        return s;
    }

    public boolean isUniform() { return bits == 0; }
    public int uniformId() { return uniform; }
    public int[] palette() { return palette; }

    public int get(int index) {
        if (bits == 0) return uniform;
        return palette[(int) ((data[index / perLong] >>> ((index % perLong) * bits)) & mask)];
    }

    public int get(int x, int y, int z) { return get((y << 8) | (z << 4) | x); }

    public void unpackTo(char[] out) {
        if (bits == 0) {
            java.util.Arrays.fill(out, 0, VOLUME, (char) uniform);
            return;
        }
        int i = 0;
        for (long word : data) {
            for (int j = 0; j < perLong && i < VOLUME; j++, i++) {
                out[i] = (char) palette[(int) (word & mask)];
                word >>>= bits;
            }
        }
    }

    /** Returns a section whose palette ids went through {@code remap}; data is shared (it only holds local indices). */
    public Section remap(int[] remap) {
        if (bits == 0) return uniform(remap[uniform]);
        int[] p = new int[palette.length];
        for (int i = 0; i < p.length; i++) p[i] = remap[palette[i]];
        return new Section(0, p, data, bits);
    }

    public long memoryBytes() {
        return bits == 0 ? 16 : 48 + palette.length * 4L + data.length * 8L;
    }

    // ---- binary form used by .nightmatic ----

    public void write(DataOutput out) throws IOException {
        if (bits == 0) {
            out.writeByte(0);
            writeVar(out, uniform);
            return;
        }
        out.writeByte(1);
        writeVar(out, palette.length);
        for (int p : palette) writeVar(out, p);
        out.writeByte(bits);
        for (long l : data) out.writeLong(l);
    }

    public static Section read(DataInput in) throws IOException {
        int kind = in.readUnsignedByte();
        if (kind == 0) return uniform(readVar(in));
        if (kind != 1) throw new IOException("Bad section kind " + kind);
        int n = readVar(in);
        if (n <= 0 || n > VOLUME) throw new IOException("Bad section palette size " + n);
        int[] pal = new int[n];
        for (int i = 0; i < n; i++) pal[i] = readVar(in);
        int bits = in.readUnsignedByte();
        if (bits < 1 || bits > 16) throw new IOException("Bad section bits " + bits);
        int per = 64 / bits;
        long[] data = new long[(VOLUME + per - 1) / per];
        for (int i = 0; i < data.length; i++) data[i] = in.readLong();
        return new Section(0, pal, data, bits);
    }

    static void writeVar(DataOutput out, int v) throws IOException {
        while ((v & ~0x7F) != 0) {
            out.writeByte((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.writeByte(v);
    }

    static int readVar(DataInput in) throws IOException {
        int v = 0, shift = 0, b;
        do {
            b = in.readUnsignedByte();
            v |= (b & 0x7F) << shift;
            shift += 7;
            if (shift > 35) throw new IOException("VarInt too long");
        } while ((b & 0x80) != 0);
        return v;
    }
}
