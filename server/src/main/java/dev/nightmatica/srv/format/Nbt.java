package dev.nightmatica.srv.format;

import org.enginehub.linbus.stream.LinBinaryIO;
import org.enginehub.linbus.tree.*;

import java.io.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/** Small null-safe helpers over FAWE's bundled LinBus NBT library. */
public final class Nbt {
    private Nbt() {}

    public static LinCompoundTag readRoot(DataInput in) throws IOException {
        return LinRootEntry.readFrom(LinBinaryIO.read(in)).value();
    }

    public static LinCompoundTag readGzip(InputStream in) throws IOException {
        return readRoot(new DataInputStream(new BufferedInputStream(new GZIPInputStream(in, 1 << 16), 1 << 16)));
    }

    public static byte[] writeRoot(LinCompoundTag t) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (DataOutputStream d = new DataOutputStream(bo)) {
            LinBinaryIO.write(d, new LinRootEntry("", t));
        }
        return bo.toByteArray();
    }

    public static byte[] writeGzip(LinCompoundTag t) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (DataOutputStream d = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(bo, 1 << 16), 1 << 16))) {
            LinBinaryIO.write(d, new LinRootEntry("", t));
        }
        return bo.toByteArray();
    }

    public static LinTag<?> get(LinCompoundTag t, String k) {
        return t == null ? null : t.value().get(k);
    }

    public static boolean has(LinCompoundTag t, String k) { return get(t, k) != null; }

    public static int getInt(LinCompoundTag t, String k, int def) {
        return get(t, k) instanceof LinNumberTag<?> n ? n.value().intValue() : def;
    }

    public static long getLong(LinCompoundTag t, String k, long def) {
        return get(t, k) instanceof LinNumberTag<?> n ? n.value().longValue() : def;
    }

    public static boolean getBool(LinCompoundTag t, String k, boolean def) {
        return get(t, k) instanceof LinNumberTag<?> n ? n.value().intValue() != 0 : def;
    }

    public static String getString(LinCompoundTag t, String k, String def) {
        return get(t, k) instanceof LinStringTag s ? s.value() : def;
    }

    public static int[] getIntArray(LinCompoundTag t, String k) {
        return get(t, k) instanceof LinIntArrayTag a ? a.value() : null;
    }

    public static long[] getLongArray(LinCompoundTag t, String k) {
        return get(t, k) instanceof LinLongArrayTag a ? a.value() : null;
    }

    public static LinCompoundTag getCompound(LinCompoundTag t, String k) {
        return get(t, k) instanceof LinCompoundTag c ? c : LinCompoundTag.builder().build();
    }

    public static List<LinTag<?>> getList(LinCompoundTag t, String k) {
        if (get(t, k) instanceof LinListTag<?> l) return new ArrayList<>(l.value());
        return new ArrayList<>();
    }

    public static List<LinCompoundTag> getCompounds(LinCompoundTag t, String k) {
        List<LinCompoundTag> out = new ArrayList<>();
        for (LinTag<?> e : getList(t, k)) if (e instanceof LinCompoundTag c) out.add(c);
        return out;
    }

    public static double[] getDoubles(LinCompoundTag t, String k) {
        List<LinTag<?>> l = getList(t, k);
        double[] d = new double[l.size()];
        for (int i = 0; i < d.length; i++) d[i] = l.get(i) instanceof LinNumberTag<?> n ? n.value().doubleValue() : 0;
        return d;
    }

    public static LinListTag<LinDoubleTag> doubles(double... v) {
        List<LinDoubleTag> l = new ArrayList<>(v.length);
        for (double d : v) l.add(LinDoubleTag.of(d));
        return LinListTag.of(LinTagType.doubleTag(), l);
    }

    public static LinListTag<LinCompoundTag> compounds(List<LinCompoundTag> l) {
        return l.isEmpty() ? LinListTag.empty(LinTagType.compoundTag()) : LinListTag.of(LinTagType.compoundTag(), l);
    }

    /** "minecraft:oak_stairs" + {facing:east} -> "minecraft:oak_stairs[facing=east]". */
    public static String stateString(LinCompoundTag c) {
        String name = getString(c, "Name", "minecraft:air");
        LinCompoundTag props = getCompound(c, "Properties");
        if (props.value().isEmpty()) return name;
        StringBuilder sb = new StringBuilder(name).append('[');
        boolean first = true;
        for (Map.Entry<String, LinTag<?>> e : props.value().entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append(e.getKey()).append('=').append(e.getValue() instanceof LinStringTag s ? s.value() : String.valueOf(e.getValue().value()));
        }
        return sb.append(']').toString();
    }

    /** Inverse of {@link #stateString}. */
    public static LinCompoundTag stateCompound(String s) {
        LinCompoundTag.Builder b = LinCompoundTag.builder();
        int br = s.indexOf('[');
        b.putString("Name", br < 0 ? s : s.substring(0, br));
        if (br >= 0 && s.endsWith("]") && s.length() > br + 2) {
            LinCompoundTag.Builder p = LinCompoundTag.builder();
            for (String kv : s.substring(br + 1, s.length() - 1).split(",")) {
                int eq = kv.indexOf('=');
                if (eq > 0) p.putString(kv.substring(0, eq), kv.substring(eq + 1));
            }
            b.put("Properties", p.build());
        }
        return b.build();
    }
}
