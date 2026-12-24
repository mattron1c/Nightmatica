package dev.nightmatica.srv.format;

import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardReader;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardWriter;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.zip.GZIPInputStream;

/**
 * Registers .nightmatic and .litematic as real FAWE clipboard formats, so every FAWE feature that takes
 * a schematic (//schem load / save / list, //download, brushes using schematics...) understands them.
 */
public final class NightFormats {
    private NightFormats() {}

    public static final ClipboardFormat NIGHTMATIC = new ClipboardFormat() {
        public String getName() { return "Nightmatic"; }
        public Set<String> getAliases() { return Set.of("nightmatic", "nightmatica", "nm"); }
        public ClipboardReader getReader(InputStream in) { return new NightmaticReader(in); }
        public ClipboardWriter getWriter(OutputStream out) { return new NightmaticWriter(out); }
        public String getPrimaryFileExtension() { return "nightmatic"; }
        public Set<String> getFileExtensions() { return Set.of("nightmatic"); }
        public Set<String> getExplicitFileExtensions() { return Set.of("nightmatic"); }

        @Override
        public boolean isFormat(File file) {
            if (!file.getName().toLowerCase().endsWith(".nightmatic")) return false;
            try (InputStream in = new FileInputStream(file)) {
                return isFormat(in);
            } catch (IOException e) {
                return false;
            }
        }

        @Override
        public boolean isFormat(InputStream in) {
            try {
                byte[] b = in.readNBytes(8);
                return Arrays.equals(b, NightmaticReader.MAGIC);
            } catch (IOException e) {
                return false;
            }
        }

        @Override
        public Clipboard load(File file) throws IOException {
            // random access on the file itself: no spooling, parallel inflate
            try (Source s = Source.of(file.toPath())) {
                return NightmaticReader.read(s, UUID.randomUUID(), null);
            }
        }
    };

    public static final ClipboardFormat LITEMATIC = new ClipboardFormat() {
        public String getName() { return "Litematic"; }
        public Set<String> getAliases() { return Set.of("litematic", "litematica", "lm"); }
        public ClipboardReader getReader(InputStream in) { return new LitematicReader(in); }
        public ClipboardWriter getWriter(OutputStream out) { return new LitematicWriter(out); }
        public String getPrimaryFileExtension() { return "litematic"; }
        public Set<String> getFileExtensions() { return Set.of("litematic"); }
        public Set<String> getExplicitFileExtensions() { return Set.of("litematic"); }

        @Override
        public boolean isFormat(File file) {
            if (!file.getName().toLowerCase().endsWith(".litematic")) return false;
            try (InputStream in = new FileInputStream(file)) {
                return isFormat(in);
            } catch (IOException e) {
                return false;
            }
        }

        @Override
        public boolean isFormat(InputStream in) {
            // gzip NBT whose root starts with Litematica's own key (a .schem never has it)
            try (InputStream g = new GZIPInputStream(new BufferedInputStream(in), 4096)) {
                byte[] head = g.readNBytes(4096);
                return new String(head, StandardCharsets.ISO_8859_1).contains("MinecraftDataVersion");
            } catch (IOException e) {
                return false;
            }
        }
    };

    private static boolean registered;

    public static synchronized void register() {
        if (registered) return;
        registered = true;
        for (ClipboardFormat f : new ClipboardFormat[]{NIGHTMATIC, LITEMATIC}) {
            try {
                if (ClipboardFormats.findByAlias(f.getAliases().iterator().next()) == null) ClipboardFormats.registerClipboardFormat(f);
            } catch (Throwable t) {
                Env.log.warning("Could not register " + f.getName() + " with FAWE: " + t);
            }
        }
    }

    /** Our reader for our formats, FAWE's for everything else. */
    public static Clipboard load(File f) throws IOException {
        String n = f.getName().toLowerCase();
        if (n.endsWith(".nightmatic")) return NIGHTMATIC.load(f);
        if (n.endsWith(".litematic")) {
            try (InputStream in = new BufferedInputStream(new FileInputStream(f), 1 << 16)) {
                return new LitematicReader(in).read();
            }
        }
        ClipboardFormat fmt = ClipboardFormats.findByFile(f);
        if (fmt == null) throw new IOException("Unknown schematic format: " + f.getName());
        try (InputStream in = new BufferedInputStream(new FileInputStream(f), 1 << 16)) {
            return fmt.getReader(in).read();
        } catch (Exception first) {
            if (!n.endsWith(".schem")) throw first instanceof IOException io ? io : new IOException(first);
            // FAWE rejects a whole .schem over one bad entity ("Missing position for entity ..."): repair and retry
            SchemSanitizer.Result r;
            try {
                r = SchemSanitizer.sanitize(f);
            } catch (Exception e) {
                throw first instanceof IOException io ? io : new IOException(first);
            }
            if (!r.changed()) throw first instanceof IOException io ? io : new IOException(first);
            Env.log.info("Repaired entities of " + f.getName() + " while loading (" + r.clamped() + " moved inside, "
                    + r.dropped() + " outside the box dropped, " + r.cleaned() + " cleaned) - FAWE said: " + first.getMessage());
            byte[] fixed = Nbt.writeGzip(r.root());
            try (InputStream in = new ByteArrayInputStream(fixed)) {
                return fmt.getReader(in).read();
            }
        }
    }

    /** Repairs a .schem on disk (keeps a backup). @return the repair result, or null if nothing was wrong */
    public static SchemSanitizer.Result repairFile(File f, File backupDir) throws IOException {
        SchemSanitizer.Result r = SchemSanitizer.sanitize(f);
        if (!r.changed()) return null;
        if (backupDir != null) {
            backupDir.mkdirs();
            File b = new File(backupDir, f.getName());
            if (!b.exists()) java.nio.file.Files.copy(f.toPath(), b.toPath());
        }
        File part = new File(f.getPath() + ".part");
        java.nio.file.Files.write(part.toPath(), Nbt.writeGzip(r.root()));
        long mtime = f.lastModified();
        java.nio.file.Files.move(part.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        f.setLastModified(mtime);
        return r;
    }
}
