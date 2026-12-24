package dev.nightmatica.io;

import dev.nightmatica.schematic.Clip;
import dev.nightmatica.schematic.ClipMeta;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

/** Picks the reader / writer by file extension. */
public final class Formats {
    private Formats() {}

    public enum Format {
        NIGHTMATIC("nightmatic", ".nightmatic", 0xFFB48CFF),
        SCHEM("schem", ".schem", 0xFF6FD3FF),
        LITEMATIC("litematic", ".litematic", 0xFF7CE0A8);

        public final String id, ext;
        public final int color;
        Format(String id, String ext, int color) { this.id = id; this.ext = ext; this.color = color; }

        public static Format byId(String s) {
            for (Format f : values()) if (f.id.equalsIgnoreCase(s) || f.ext.equalsIgnoreCase(s)) return f;
            return null;
        }
    }

    public static Format of(Path p) {
        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        for (Format f : Format.values()) if (n.endsWith(f.ext)) return f;
        return null;
    }

    public static boolean supported(Path p) { return of(p) != null; }

    public static Clip read(Path p, Progress progress, ExecutorService pool, int threads) throws IOException {
        Format f = of(p);
        if (f == null) throw new IOException("Unknown schematic type: " + p.getFileName());
        StateCodec.unknownStates = 0;
        Clip c = switch (f) {
            case NIGHTMATIC -> NightmaticFormat.read(p, progress, pool, threads);
            case SCHEM -> SchemFormat.read(p, progress);
            case LITEMATIC -> LitematicFormat.read(p, progress);
        };
        c.meta.sourceFormat = f.id;
        return c;
    }

    public static void write(Clip c, Path p, Format f, Progress progress, ExecutorService pool, int level, int threads) throws IOException {
        java.nio.file.Files.createDirectories(p.getParent());
        c.meta.modified = System.currentTimeMillis();
        try {
            switch (f) {
                case NIGHTMATIC -> NightmaticFormat.write(c, p, progress, pool, level, threads);
                case SCHEM -> SchemFormat.write(c, p, progress, pool, level, threads);
                case LITEMATIC -> LitematicFormat.write(c, p, progress, pool, level, threads);
            }
        } catch (IOException | RuntimeException e) {
            // never leave half-written temp files behind (cancel, disk full, ...)
            try { java.nio.file.Files.deleteIfExists(p.resolveSibling(p.getFileName() + ".part")); } catch (IOException ignored) {}
            throw e;
        }
    }

    /** Cheap metadata for the library list. Only .nightmatic can answer without decoding blocks. */
    public static ClipMeta quickMeta(Path p, int[] sizeOut) {
        if (of(p) != Format.NIGHTMATIC) return null;
        try {
            NightmaticFormat.Header h = NightmaticFormat.readHeader(p);
            int[] s = h.size();
            System.arraycopy(s, 0, sizeOut, 0, 3);
            return h.meta();
        } catch (Exception e) {
            return null;
        }
    }

    public static Path withFormat(Path p, Format f) {
        String n = p.getFileName().toString();
        Format cur = of(p);
        if (cur != null) n = n.substring(0, n.length() - cur.ext.length());
        return p.resolveSibling(n + f.ext);
    }
}
