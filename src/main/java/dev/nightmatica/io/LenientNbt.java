package dev.nightmatica.io;

import net.minecraft.nbt.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;

/**
 * NBT reader that survives a file which ends too early. Litematica cannot finish saving very large
 * areas: its files are cut off in the middle of the block array (seen at exactly 512 MB uncompressed).
 * Vanilla's reader throws on such files; this one keeps everything up to the cut, including the part of
 * the block array that made it, so most of the build can still be recovered.
 */
public final class LenientNbt {
    private LenientNbt() {}

    public static final class Result {
        public final CompoundTag root;
        /** null when the file was complete, otherwise where it was cut off. */
        public final String truncatedAt;
        Result(CompoundTag root, String truncatedAt) { this.root = root; this.truncatedAt = truncatedAt; }
    }

    private static final class Cut extends RuntimeException {
        final String where;
        Cut(String where) { super(where, null, false, false); this.where = where; }
    }

    public static Result readCompressed(Path file) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(file), 1 << 16), 1 << 16))) {
            int type;
            try {
                type = in.readUnsignedByte();
                if (type != Tag.TAG_COMPOUND) throw new IOException("Not an NBT compound file");
                in.readUTF();
            } catch (EOFException e) {
                throw new IOException("Empty file");
            }
            CompoundTag root = new CompoundTag();
            String cut = null;
            try {
                readCompound(in, root, "", 0);
            } catch (Cut c) {
                cut = c.where;
            }
            return new Result(root, cut);
        }
    }

    private static void readCompound(DataInputStream in, CompoundTag into, String path, int depth) {
        if (depth > 512) throw new Cut(path + " (too deep)");
        while (true) {
            int t = u8(in, path);
            if (t == Tag.TAG_END) return;
            String name = utf(in, path);
            String p = path.isEmpty() ? name : path + "." + name;
            Tag v = payload(in, t, p, depth, into, name);
            if (v != null) into.put(name, v);
        }
    }

    /** For containers the partial value is already attached to {@code parent} before reading on. */
    private static Tag payload(DataInputStream in, int t, String path, int depth, CompoundTag parent, String name) {
        try {
            switch (t) {
                case Tag.TAG_BYTE: return ByteTag.valueOf(in.readByte());
                case Tag.TAG_SHORT: return ShortTag.valueOf(in.readShort());
                case Tag.TAG_INT: return IntTag.valueOf(in.readInt());
                case Tag.TAG_LONG: return LongTag.valueOf(in.readLong());
                case Tag.TAG_FLOAT: return FloatTag.valueOf(in.readFloat());
                case Tag.TAG_DOUBLE: return DoubleTag.valueOf(in.readDouble());
                case Tag.TAG_STRING: return StringTag.valueOf(in.readUTF());
                case Tag.TAG_BYTE_ARRAY: {
                    int n = in.readInt();
                    if (n < 0) throw new Cut(path);
                    byte[] b = new byte[n];
                    in.readFully(b);
                    return new ByteArrayTag(b);
                }
                case Tag.TAG_INT_ARRAY: {
                    int n = in.readInt();
                    if (n < 0) throw new Cut(path);
                    int[] a = new int[n];
                    for (int i = 0; i < n; i++) a[i] = in.readInt();
                    return new IntArrayTag(a);
                }
                case Tag.TAG_LONG_ARRAY: {
                    int n = in.readInt();
                    if (n < 0) throw new Cut(path);
                    long[] a = new long[n];
                    int i = 0;
                    try {
                        for (; i < n; i++) a[i] = in.readLong();
                    } catch (EOFException e) {
                        // keep what arrived: the reader treats missing longs as air
                        if (parent != null) parent.put(name, new LongArrayTag(java.util.Arrays.copyOf(a, i)));
                        throw new Cut(path + " (" + i + " of " + n + " values)");
                    }
                    return new LongArrayTag(a);
                }
                case Tag.TAG_LIST: {
                    int et = in.readUnsignedByte();
                    int n = in.readInt();
                    ListTag l = new ListTag();
                    if (parent != null) parent.put(name, l);
                    for (int i = 0; i < n; i++) {
                        Tag e = payload(in, et, path + "[" + i + "]", depth + 1, null, null);
                        if (e != null) l.add(e);
                    }
                    return l;
                }
                case Tag.TAG_COMPOUND: {
                    CompoundTag c = new CompoundTag();
                    if (parent != null) parent.put(name, c);
                    readCompound(in, c, path, depth + 1);
                    return c;
                }
                default:
                    throw new Cut(path + " (bad tag " + t + ")");
            }
        } catch (EOFException e) {
            throw new Cut(path);
        } catch (IOException e) {
            throw new Cut(path + " (" + e.getMessage() + ")");
        }
    }

    private static int u8(DataInputStream in, String path) {
        try {
            return in.readUnsignedByte();
        } catch (IOException e) {
            throw new Cut(path);
        }
    }

    private static String utf(DataInputStream in, String path) {
        try {
            return in.readUTF();
        } catch (IOException e) {
            throw new Cut(path);
        }
    }

    static String ascii(byte[] b) { return new String(b, StandardCharsets.ISO_8859_1); }
}
