package dev.nightmatica;

import dev.nightmatica.io.Formats;
import dev.nightmatica.schematic.ClipMeta;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/** Schematic files on disk: Nightmatica's folder, Litematica's folder and the client WorldEdit folder. */
public final class Library {
    private Library() {}

    public enum Source {
        NIGHTMATICA("Nightmatica"), LITEMATICA("Litematica"), WORLDEDIT("WorldEdit");
        public final String label;
        Source(String l) { label = l; }
        public Path dir() {
            return switch (this) {
                case NIGHTMATICA -> Nightmatica.schematicsDir();
                case LITEMATICA -> Nightmatica.litematicaDir();
                case WORLDEDIT -> Nightmatica.worldEditDir();
            };
        }
    }

    /** @param kept true for a Litematica schematic that only exists as Nightmatica's kept copy (the original is gone) */
    public record Entry(Path path, Source source, Formats.Format format, long size, long modified, String name, String folder, boolean kept) {}

    /** Hidden folder inside .minecraft/nightmatica where copies of Litematica's schematics are kept. */
    public static Path keptDir() { return Nightmatica.schematicsDir().resolve(".litematica"); }

    /** The Litematica tab shows while Litematica is installed and stays after it was removed. */
    public static boolean litematicaTab() {
        NmConfig c = NmConfig.get();
        if (Nightmatica.litematicaInstalled() && !c.litematicaSeen) { c.litematicaSeen = true; NmConfig.save(); }
        return c.litematicaSeen || Nightmatica.litematicaInstalled();
    }

    private static volatile long lastSync;
    private static final java.util.concurrent.atomic.AtomicBoolean SYNCING = new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Copies every schematic in Litematica's folder into {@link #keptDir()} (new or changed files only), in the
     * background. Deleting Litematica - or its schematics folder - then no longer loses them.
     */
    public static void syncLitematica(boolean force) {
        NmConfig c = NmConfig.get();
        if (!c.keepLitematicaCopies || !litematicaTab()) return;
        if (!force && System.currentTimeMillis() - lastSync < 20_000) return;
        if (!SYNCING.compareAndSet(false, true)) return;
        lastSync = System.currentTimeMillis();
        Thread t = new Thread(() -> {
            int copied = 0;
            try {
                Path src = Nightmatica.litematicaDir();
                if (!Files.isDirectory(src)) return;
                Path dst = keptDir();
                List<Path> files;
                try (Stream<Path> s = Files.walk(src, 4)) { files = s.filter(Files::isRegularFile).filter(Formats::supported).toList(); }
                for (Path p : files) {
                    try {
                        Path rel = src.relativize(p);
                        if (rel.toString().startsWith(".")) continue;
                        Path out = dst.resolve(rel.toString());
                        long size = Files.size(p), mod = Files.getLastModifiedTime(p).toMillis();
                        if (Files.isRegularFile(out) && Files.size(out) == size && Files.getLastModifiedTime(out).toMillis() == mod) continue;
                        Files.createDirectories(out.getParent());
                        Path part = out.resolveSibling(out.getFileName() + ".part");
                        Files.copy(p, part, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        Files.setLastModifiedTime(part, Files.getLastModifiedTime(p));
                        Files.move(part, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        copied++;
                    } catch (Exception e) {
                        Nightmatica.LOG.warn("Could not keep a copy of {}", p, e);
                    }
                }
                if (copied > 0) {
                    Nightmatica.LOG.info("Kept copies of {} Litematica schematics in {}", copied, dst);
                    invalidate();
                }
            } catch (Exception e) {
                Nightmatica.LOG.warn("Litematica sync failed", e);
            } finally {
                SYNCING.set(false);
            }
        }, "Nightmatica-LitematicaSync");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /** The kept copy that belongs to a file in Litematica's folder, or the original for a kept copy. */
    public static Path twin(Path p) {
        Path a = p.toAbsolutePath().normalize();
        Path lit = Nightmatica.litematicaDir().toAbsolutePath().normalize(), kept = keptDir().toAbsolutePath().normalize();
        if (a.startsWith(lit)) return kept.resolve(lit.relativize(a).toString());
        if (a.startsWith(kept)) return lit.resolve(kept.relativize(a).toString());
        return null;
    }

    public static boolean isKeptCopy(Path p) { return p.toAbsolutePath().normalize().startsWith(keptDir().toAbsolutePath().normalize()); }

    /** Known details (from headers or from loading the file once this session). */
    public record Info(ClipMeta meta, int sx, int sy, int sz, long modified) {}

    private static final Map<Path, Info> INFO = new ConcurrentHashMap<>();
    private static final Map<Path, Boolean> PENDING = new ConcurrentHashMap<>();

    public static List<Entry> scan(Source src) {
        List<Entry> out = scanDir(src, src.dir(), false);
        if (src == Source.LITEMATICA && litematicaTab()) {
            // kept copies fill in whatever is no longer in Litematica's folder
            java.util.Set<String> have = new java.util.HashSet<>();
            for (Entry e : out) have.add(e.folder() + "/" + e.path().getFileName());
            for (Entry e : scanDir(src, keptDir(), true)) if (!have.contains(e.folder() + "/" + e.path().getFileName())) out.add(e);
            out.sort(Comparator.comparingLong(Entry::modified).reversed());
        }
        return out;
    }

    private static List<Entry> scanDir(Source src, Path dir, boolean kept) {
        List<Entry> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (Stream<Path> s = Files.walk(dir, 4)) {
            s.filter(Files::isRegularFile).filter(Formats::supported).forEach(p -> {
                try {
                    String fn = p.getFileName().toString();
                    Formats.Format f = Formats.of(p);
                    Path rel = dir.relativize(p.getParent());
                    String folder = rel.toString().replace('\\', '/');
                    if (folder.startsWith(".")) return;
                    out.add(new Entry(p, src, f, Files.size(p), Files.getLastModifiedTime(p).toMillis(),
                            fn.substring(0, fn.length() - f.ext.length()), folder, kept));
                } catch (Exception ignored) {}
            });
        } catch (Exception e) {
            Nightmatica.LOG.warn("Could not list {}", dir, e);
        }
        out.sort(Comparator.comparingLong(Entry::modified).reversed());
        return out;
    }

    private static final Map<Source, List<Entry>> SCAN_CACHE = new ConcurrentHashMap<>();
    private static final Map<Source, Long> SCAN_TIME = new ConcurrentHashMap<>();

    /** Like {@link #scan} but reuses the listing for a couple of seconds (typing in search re-filters constantly). */
    public static List<Entry> scanCached(Source src) {
        Long t = SCAN_TIME.get(src);
        List<Entry> l = SCAN_CACHE.get(src);
        if (l == null || t == null || System.currentTimeMillis() - t > 2500) {
            l = scan(src);
            SCAN_CACHE.put(src, l);
            SCAN_TIME.put(src, System.currentTimeMillis());
        }
        return l;
    }

    public static void invalidate() { SCAN_TIME.clear(); }

    private static String favKey(Path p) { return p.toAbsolutePath().normalize().toString().replace('\\', '/'); }

    public static boolean favorite(Path p) { return dev.nightmatica.NmConfig.get().favorites.contains(favKey(p)); }

    public static void toggleFavorite(Path p) {
        var favs = dev.nightmatica.NmConfig.get().favorites;
        String k = favKey(p);
        if (!favs.remove(k)) favs.add(k);
        dev.nightmatica.NmConfig.save();
    }

    public static Info info(Entry e) {
        Info i = INFO.get(e.path());
        if (i != null && i.modified() == e.modified()) return i;
        if (e.format() == Formats.Format.NIGHTMATIC && PENDING.putIfAbsent(e.path(), true) == null) {
            Nightmatica.pool().execute(() -> {
                try {
                    int[] s = new int[3];
                    ClipMeta m = Formats.quickMeta(e.path(), s);
                    if (m != null) INFO.put(e.path(), new Info(m, s[0], s[1], s[2], e.modified()));
                } finally {
                    PENDING.remove(e.path());
                }
            });
        }
        return null;
    }

    public static void remember(Path p, dev.nightmatica.schematic.Clip c) {
        try {
            INFO.put(p, new Info(c.meta, c.sizeX, c.sizeY, c.sizeZ, Files.getLastModifiedTime(p).toMillis()));
        } catch (Exception ignored) {}
    }

    /** Resolves what a user typed in a command: a name in the Nightmatica folder, with or without extension, or a path. */
    public static Path resolve(String typed) {
        Path direct = Nightmatica.schematicsDir().resolve(typed);
        if (Files.isRegularFile(direct)) return direct;
        for (Formats.Format f : Formats.Format.values()) {
            Path p = Nightmatica.schematicsDir().resolve(typed + f.ext);
            if (Files.isRegularFile(p)) return p;
        }
        for (Source s : new Source[]{Source.LITEMATICA, Source.WORLDEDIT}) {
            Path p = s.dir().resolve(typed);
            if (Files.isRegularFile(p)) return p;
            for (Formats.Format f : Formats.Format.values()) {
                Path q = s.dir().resolve(typed + f.ext);
                if (Files.isRegularFile(q)) return q;
            }
        }
        return null;
    }

    /** Names for tab completion. Litematica files get a "litematica/" prefix. */
    public static List<String> completions() {
        List<String> l = new ArrayList<>();
        for (Entry e : scan(Source.NIGHTMATICA)) l.add(Nightmatica.schematicsDir().relativize(e.path()).toString().replace('\\', '/'));
        return l;
    }
}
