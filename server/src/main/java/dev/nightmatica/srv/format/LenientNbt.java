package dev.nightmatica.srv.format;

import org.enginehub.linbus.tree.*;

import java.io.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Gzip NBT reader that keeps everything up to the point where a file ends too early. Litematica cannot
 * finish saving very large areas - the file stops in the middle of the block array - and normal readers
 * reject those files completely. Here the part of the block array that arrived is kept.
 */
public final class LenientNbt {
    private final DataInputStream in;
    /** null while the data is complete, otherwise where it was cut off. */
    public String cut;

    private LenientNbt(DataInputStream in) { this.in = in; }

    public record Result(LinCompoundTag root, String truncatedAt) {}

    public static Result readGzip(InputStream raw) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(raw, 1 << 16), 1 << 16));
        int t = in.readUnsignedByte();
        if (t != 10) throw new IOException("Not an NBT compound file");
        in.readUTF();
        LenientNbt r = new LenientNbt(in);
        LinCompoundTag root = r.compound("", 0);
        return new Result(root, r.cut);
    }

    private LinCompoundTag compound(String path, int depth) {
        LinCompoundTag.Builder b = LinCompoundTag.builder();
        if (depth > 512) { cut = path + " (too deep)"; return b.build(); }
        while (cut == null) {
            int t;
            String name;
            try {
                t = in.readUnsignedByte();
                if (t == 0) break;
                name = in.readUTF();
            } catch (IOException e) {
                cut = path;
                break;
            }
            LinTag<?> v = payload(t, path.isEmpty() ? name : path + "." + name, depth);
            if (v != null) b.put(name, v);
        }
        return b.build();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private LinTag<?> payload(int t, String path, int depth) {
        try {
            switch (t) {
                case 1: return LinByteTag.of(in.readByte());
                case 2: return LinShortTag.of(in.readShort());
                case 3: return LinIntTag.of(in.readInt());
                case 4: return LinLongTag.of(in.readLong());
                case 5: return LinFloatTag.of(in.readFloat());
                case 6: return LinDoubleTag.of(in.readDouble());
                case 8: return LinStringTag.of(in.readUTF());
                case 7: {
                    int n = in.readInt();
                    if (n < 0) { cut = path; return null; }
                    byte[] b = new byte[n];
                    in.readFully(b);
                    return LinByteArrayTag.of(b);
                }
                case 11: {
                    int n = in.readInt();
                    if (n < 0) { cut = path; return null; }
                    int[] a = new int[n];
                    for (int i = 0; i < n; i++) a[i] = in.readInt();
                    return LinIntArrayTag.of(a);
                }
                case 12: {
                    int n = in.readInt();
                    if (n < 0) { cut = path; return null; }
                    long[] a = new long[n];
                    int i = 0;
                    try {
                        for (; i < n; i++) a[i] = in.readLong();
                    } catch (EOFException e) {
                        cut = path + " (" + i + " of " + n + " values)";
                        return LinLongArrayTag.of(Arrays.copyOf(a, i));
                    }
                    return LinLongArrayTag.of(a);
                }
                case 9: {
                    int et = in.readUnsignedByte();
                    int n = in.readInt();
                    List<LinTag<?>> l = new ArrayList<>();
                    for (int i = 0; i < n && cut == null; i++) {
                        LinTag<?> e = payload(et, path + "[" + i + "]", depth + 1);
                        if (e != null && cut == null) l.add(e);
                    }
                    if (l.isEmpty()) return LinListTag.empty(LinTagType.fromId(org.enginehub.linbus.common.LinTagId.fromId(et == 0 ? 10 : et)));
                    return LinListTag.of((LinTagType) l.get(0).type(), (List) l);
                }
                case 10: return compound(path, depth + 1);
                default:
                    cut = path + " (bad tag " + t + ")";
                    return null;
            }
        } catch (EOFException e) {
            cut = path;
            return null;
        } catch (IOException e) {
            cut = path + " (" + e.getMessage() + ")";
            return null;
        }
    }
}
