package dev.nightmatica;

import dev.nightmatica.compat.Nbts;
import dev.nightmatica.io.Formats;
import dev.nightmatica.io.NightmaticFormat;
import dev.nightmatica.job.JobManager;
import dev.nightmatica.job.TaskJob;
import dev.nightmatica.schematic.Clip;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/**
 * One-time upgrade of schematics saved by older Nightmatica versions: .schem files get FAWE-conformant
 * entities (the V1-V3 writer kept UUIDs and a relative block_pos, so FAWE could not spawn them), and
 * .nightmatic files get cleaned entities, a preview and a block count when those were missing.
 * Originals are kept in nightmatica/.backup-v3/.
 */
public final class FileUpgrade {
    private FileUpgrade() {}

    public static final int LEVEL = 5;
    /** Marker the current writers put into every file, so upgraded or new files are never touched again. */
    public static final String WRITER = "nightmatica-v5";

    public static void runIfNeeded() {
        NmConfig c = NmConfig.get();
        if (c.upgradedTo >= LEVEL) return;
        start(false);
    }

    public static void start(boolean manual) {
        JobManager.start(new TaskJob<Integer>("Upgrade saved schematics", job -> {
            Path dir = Nightmatica.schematicsDir();
            List<Path> files = new ArrayList<>();
            try (Stream<Path> s = Files.walk(dir, 5)) {
                s.filter(Files::isRegularFile).filter(p -> {
                    String rel = dir.relativize(p).toString().replace('\\', '/');
                    if (rel.startsWith(".") || rel.contains("/.")) return false;
                    Formats.Format f = Formats.of(p);
                    return f == Formats.Format.SCHEM || f == Formats.Format.NIGHTMATIC;
                }).forEach(files::add);
            }
            NmConfig cfg = NmConfig.get();
            int upgraded = 0, i = 0;
            for (Path p : files) {
                job.detail(++i + "/" + files.size() + ": " + p.getFileName());
                try {
                    // converted from a .litematic that is still around? V3/V4 put its entities in the wrong place
                    // whenever the region had a negative size, so convert it again from the source
                    Path src = litematicSource(dir, p);
                    boolean redo = src != null && !isCurrent(p);
                    if (!redo && !needsUpgrade(p)) continue;
                    Path backup = dir.resolve(".backup-v3").resolve(dir.relativize(p).toString());
                    Files.createDirectories(backup.getParent());
                    if (!Files.exists(backup)) Files.copy(p, backup, StandardCopyOption.COPY_ATTRIBUTES);
                    Formats.Format f = Formats.of(p);
                    Clip clip = Formats.read(redo ? src : p, job, Nightmatica.pool(), cfg.threads());
                    if (clip.meta.preview == null) dev.nightmatica.schematic.Preview.compute(clip, 128);
                    if (clip.meta.nonAir < 0) clip.meta.nonAir = clip.countNonAir();
                    long mod = Files.getLastModifiedTime(p).toMillis();
                    Formats.write(clip, p, f, job, Nightmatica.pool(), cfg.compressionLevel(f == Formats.Format.NIGHTMATIC), cfg.threads());
                    // keep the library order (sorted by date) stable
                    Files.setLastModifiedTime(p, java.nio.file.attribute.FileTime.fromMillis(mod));
                    upgraded++;
                } catch (java.util.concurrent.CancellationException ce) {
                    throw ce;
                } catch (Exception e) {
                    Nightmatica.LOG.warn("Could not upgrade {}", p, e);
                }
            }
            job.setResult(upgraded == 0 ? "Everything was up to date" : upgraded + " file(s) upgraded, originals in .backup-v3/");
            return upgraded;
        }, n -> {
            NmConfig cfg = NmConfig.get();
            cfg.upgradedTo = LEVEL;
            NmConfig.save();
            Library.invalidate();
            if (n > 0 || manual) Nightmatica.good(n == 0 ? "All saved schematics are up to date."
                    : "Upgraded " + n + " saved schematic(s): entities now load in FAWE. Originals kept in nightmatica/.backup-v3/.");
        }));
    }

    /** The .litematic a file in the Nightmatica folder was converted from (same name), or null. */
    static Path litematicSource(Path dir, Path p) {
        String rel = dir.relativize(p).toString().replace(java.io.File.separatorChar, '/');
        if (rel.startsWith("litematica/")) rel = rel.substring("litematica/".length());
        int dot = rel.lastIndexOf('.');
        if (dot <= 0) return null;
        String name = rel.substring(0, dot) + ".litematic";
        for (Path base : new Path[]{Nightmatica.litematicaDir(), Library.keptDir()}) {
            try {
                Path q = base.resolve(name);
                if (Files.isRegularFile(q)) return q;
            } catch (Exception ignored) {}
        }
        return null;
    }

    /** Already written by this version? */
    static boolean isCurrent(Path p) throws IOException {
        Formats.Format f = Formats.of(p);
        if (f == Formats.Format.NIGHTMATIC) return Nbts.getStringOr(NightmaticFormat.readHeader(p).tag(), "Writer", "").equals(WRITER);
        if (f != Formats.Format.SCHEM) return true;
        byte[] head;
        try (InputStream in = new GZIPInputStream(Files.newInputStream(p), 1 << 16)) {
            head = in.readNBytes(64 * 1024);
        } catch (IOException e) {
            return true;
        }
        return new String(head, StandardCharsets.ISO_8859_1).contains(WRITER);
    }

    /** Written by an older Nightmatica (and not by FAWE / WorldEdit or the current version)? */
    static boolean needsUpgrade(Path p) throws IOException {
        Formats.Format f = Formats.of(p);
        if (f == Formats.Format.NIGHTMATIC) {
            var h = NightmaticFormat.readHeader(p).tag();
            String w = Nbts.getStringOr(h, "Writer", "");
            if (w.equals(WRITER)) return false;
            // V4 .nightmatic files are fine (entity positions only matter in .schem, fixed on write)
            if (w.equals("nightmatica-v4")) return false;
            return Nbts.getIntOr(h, "Entities", 0) > 0 || !h.contains("Preview") || Nbts.getLongOr(h, "NonAir", -1) < 0;
        }
        if (f == Formats.Format.SCHEM) {
            // Metadata comes before the block data in our files: peek at the first 64 KB only
            byte[] head = new byte[64 * 1024];
            int n = 0;
            try (InputStream in = new GZIPInputStream(Files.newInputStream(p), 1 << 16)) {
                int r;
                while (n < head.length && (r = in.read(head, n, head.length - n)) > 0) n += r;
            } catch (IOException e) {
                return false;
            }
            String s = new String(head, 0, n, StandardCharsets.ISO_8859_1);
            return s.contains("nightmatica") && !s.contains(WRITER);
        }
        return false;
    }
}
