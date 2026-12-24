package dev.nightmatica.srv.format;

import org.enginehub.linbus.tree.LinCompoundTag;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Repairs the entity list of a Sponge .schem so FAWE accepts it. FAWE's reader aborts the whole file
 * with "Missing position for entity X" when any entity sits at a negative coordinate (a bat or item just
 * outside the copied box), and trips over UUIDs / Pos kept inside Data. Entities up to 2 blocks outside
 * are pulled onto the border, anything further out is dropped.
 */
public final class SchemSanitizer {
    private SchemSanitizer() {}

    public record Result(LinCompoundTag root, int clamped, int dropped, int cleaned) {
        public boolean changed() { return clamped + dropped + cleaned > 0; }
    }

    public static Result sanitize(File f) throws IOException {
        LinCompoundTag root;
        try (InputStream in = Files.newInputStream(f.toPath())) {
            root = Nbt.readGzip(in);
        }
        return sanitize(root);
    }

    public static Result sanitize(LinCompoundTag root) {
        boolean wrapped = Nbt.has(root, "Schematic");
        LinCompoundTag s = wrapped ? Nbt.getCompound(root, "Schematic") : root;
        int version = Nbt.getInt(s, "Version", 2);
        int[] size = {Nbt.getInt(s, "Width", 0) & 0xFFFF, Nbt.getInt(s, "Height", 0) & 0xFFFF, Nbt.getInt(s, "Length", 0) & 0xFFFF};
        // v1/v2 keep world-space positions measured from Offset; only v3 positions are relative
        int[] off = version >= 3 ? new int[3] : orZero(Nbt.getIntArray(s, "Offset"));
        int clamped = 0, dropped = 0, cleaned = 0;
        List<LinCompoundTag> out = new ArrayList<>();
        for (LinCompoundTag e : Nbt.getCompounds(s, "Entities")) {
            String id = Nbt.getString(e, "Id", Nbt.getString(e, "id", ""));
            double[] p = Nbt.getDoubles(e, "Pos");
            if (id.isEmpty() || p.length != 3) { dropped++; continue; }
            boolean drop = false, clamp = false;
            for (int i = 0; i < 3; i++) {
                double rel = p[i] - off[i];
                if (Double.isNaN(rel) || rel < -2 || rel > size[i] + 2) { drop = true; break; }
                double c = Math.max(0, Math.min(size[i], rel));
                if (c != rel) { clamp = true; p[i] = c + off[i]; }
            }
            if (drop) { dropped++; continue; }
            if (clamp) clamped++;
            LinCompoundTag.Builder b = e.toBuilder().put("Pos", Nbt.doubles(p));
            if (version >= 3) {
                LinCompoundTag data = Nbt.getCompound(e, "Data");
                if (Nbt.has(data, "UUID") || Nbt.has(data, "Pos") || Nbt.has(data, "id") || Nbt.has(data, "UUIDMost")) {
                    cleaned++;
                    b.put("Data", Convert.without(data, "UUID", "UUIDMost", "UUIDLeast", "Pos", "id"));
                }
            }
            out.add(b.build());
        }
        if (clamped + dropped + cleaned == 0) return new Result(root, 0, 0, 0);
        LinCompoundTag ns = s.toBuilder().put("Entities", Nbt.compounds(out)).build();
        return new Result(wrapped ? root.toBuilder().put("Schematic", ns).build() : ns, clamped, dropped, cleaned);
    }

    private static int[] orZero(int[] a) { return a == null || a.length < 3 ? new int[3] : a; }
}
