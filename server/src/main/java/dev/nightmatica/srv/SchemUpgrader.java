package dev.nightmatica.srv;

import dev.nightmatica.srv.format.Nbt;
import org.bukkit.command.CommandSender;
import org.enginehub.linbus.tree.LinCompoundTag;
import org.enginehub.linbus.tree.LinIntArrayTag;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/**
 * Fixes .schem files written by Nightmatica V1-V3 that are already on the server: their entity Data
 * still had Pos/UUID and a schematic-relative block_pos, which made FAWE refuse to load the entities.
 * Rewritten files carry Writer=nightmatica-v5 so they are never touched again. Backups go to
 * &lt;schematics&gt;/.fawenight-backup/.
 */
public final class SchemUpgrader {
    private SchemUpgrader() {}

    private static final long MAX_SIZE = 512L << 20;

    public static int run(NightmaticaSRV plugin, CommandSender report) {
        Path dir = NightmaticaSRV.schematicsDir();
        List<Path> files = new ArrayList<>();
        try (Stream<Path> s = Files.walk(dir, 4)) {
            s.filter(Files::isRegularFile).filter(p -> {
                String rel = dir.relativize(p).toString().replace('\\', '/');
                return !rel.startsWith(".") && !rel.contains("/.") && rel.toLowerCase().endsWith(".schem");
            }).forEach(files::add);
        } catch (IOException e) {
            return 0;
        }
        int fixed = 0;
        for (Path p : files) {
            try {
                if (Files.size(p) > MAX_SIZE || !needsFix(p)) continue;
                if (fix(dir, p)) {
                    fixed++;
                    plugin.getLogger().info("Fixed entities in old Nightmatica schematic " + dir.relativize(p));
                }
            } catch (Exception e) {
                plugin.getLogger().warning("Could not upgrade " + p + ": " + e);
            }
        }
        if (fixed > 0) plugin.getLogger().info("Upgraded " + fixed + " old Nightmatica .schem file(s); originals in .fawenight-backup/");
        if (report != null) {
            int n = fixed;
            NightmaticaSRV.sync(() -> NightmaticaSRV.msg(report, n == 0 ? "<gray>No old Nightmatica schematics needed fixing."
                    : "<green>Fixed " + n + " old Nightmatica schematic(s). Originals in .fawenight-backup/"));
        }
        return fixed;
    }

    static boolean needsFix(Path p) {
        byte[] head;
        try (InputStream in = new GZIPInputStream(Files.newInputStream(p), 1 << 16)) {
            head = in.readNBytes(64 * 1024);
        } catch (IOException e) {
            return false;
        }
        String s = new String(head, StandardCharsets.ISO_8859_1);
        return s.contains("nightmatica") && !s.contains("nightmatica-v5");
    }

    static boolean fix(Path dir, Path p) throws IOException {
        LinCompoundTag root;
        try (InputStream in = Files.newInputStream(p)) {
            root = Nbt.readGzip(in);
        }
        boolean v4 = Nbt.getString(Nbt.getCompound(Nbt.getCompound(Nbt.getCompound(root, "Schematic"), "Metadata"), "Nightmatica"), "Writer", "").equals("nightmatica-v4");
        boolean wrapped = Nbt.has(root, "Schematic");
        LinCompoundTag s = wrapped ? Nbt.getCompound(root, "Schematic") : root;
        if (Nbt.getInt(s, "Version", 0) < 3) return false;
        LinCompoundTag md = Nbt.getCompound(s, "Metadata");
        int[] origin = Nbt.getIntArray(Nbt.getCompound(md, "WorldEdit"), "Origin");
        int[] off = Nbt.getIntArray(s, "Offset");
        int ox = 0, oy = 0, oz = 0;
        if (origin != null && origin.length >= 3) { ox = origin[0]; oy = origin[1]; oz = origin[2]; }
        if (off != null && off.length >= 3) { ox += off[0]; oy += off[1]; oz += off[2]; }

        List<LinCompoundTag> out = new ArrayList<>();
        for (LinCompoundTag e : Nbt.getCompounds(s, "Entities")) {
            if (v4) { out.add(e); continue; } // V4 already wrote clean Data; only positions get fixed below
            String id = Nbt.getString(e, "Id", "");
            if (id.isEmpty()) continue;
            LinCompoundTag data = Nbt.getCompound(e, "Data");
            LinCompoundTag.Builder db = data.toBuilder().remove("id").remove("Pos").remove("UUID").remove("UUIDMost").remove("UUIDLeast");
            int[] bp = Nbt.getIntArray(data, "block_pos");
            if (bp != null && bp.length == 3) db.put("block_pos", LinIntArrayTag.of(bp[0] + ox, bp[1] + oy, bp[2] + oz));
            out.add(e.toBuilder().put("Data", db.build()).build());
        }
        LinCompoundTag nm = Nbt.getCompound(md, "Nightmatica").toBuilder().putString("Writer", "nightmatica-v5").build();
        LinCompoundTag newMd = md.toBuilder().put("Nightmatica", nm).build();
        LinCompoundTag newS = s.toBuilder().put("Entities", Nbt.compounds(out)).put("Metadata", newMd).build();
        LinCompoundTag newRoot = wrapped ? root.toBuilder().put("Schematic", newS).build() : newS;
        // entities just outside the box (negative positions) make FAWE reject the whole file
        newRoot = dev.nightmatica.srv.format.SchemSanitizer.sanitize(newRoot).root();

        Path backup = dir.resolve(".fawenight-backup").resolve(dir.relativize(p).toString());
        Files.createDirectories(backup.getParent());
        if (!Files.exists(backup)) Files.copy(p, backup, StandardCopyOption.COPY_ATTRIBUTES);
        Path tmp = p.resolveSibling(p.getFileName() + ".part");
        Files.write(tmp, Nbt.writeGzip(newRoot));
        var mtime = Files.getLastModifiedTime(p);
        Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
        Files.setLastModifiedTime(p, mtime);
        return true;
    }
}
