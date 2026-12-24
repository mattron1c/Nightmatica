package dev.nightmatica;

import dev.nightmatica.compat.MC;
import dev.nightmatica.capture.CaptureJob;
import dev.nightmatica.io.Formats;
import dev.nightmatica.job.Job;
import dev.nightmatica.job.JobManager;
import dev.nightmatica.job.TaskJob;
import dev.nightmatica.paste.PasteJob;
import dev.nightmatica.paste.Placement;
import dev.nightmatica.paste.UndoStack;
import dev.nightmatica.schematic.Clip;
import dev.nightmatica.selection.Selection;
import dev.nightmatica.util.Fmt;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Everything the menu and the commands can do, in one place. */
public final class Actions {
    private Actions() {}

    /** The schematic currently placed in the world (shown as a box, pasted by Paste). */
    public static Placement placement;

    public static List<Formats.Format> chosenFormats() {
        NmConfig c = NmConfig.get();
        List<Formats.Format> l = new ArrayList<>();
        if (c.saveNightmatic) l.add(Formats.Format.NIGHTMATIC);
        if (c.saveSchem) l.add(Formats.Format.SCHEM);
        if (c.saveLitematic) l.add(Formats.Format.LITEMATIC);
        if (l.isEmpty()) l.add(Formats.Format.NIGHTMATIC);
        return l;
    }

    public static CaptureJob save(String name, List<Formats.Format> formats) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return null;
        if (!Selection.complete()) {
            Nightmatica.bad("Select an area first: /nightmatica pos1 and pos2, or click with the wand (" + NmConfig.get().wandItem + ").");
            return null;
        }
        if (!Selection.dimension.equals(MC.dim(mc.level))) {
            Nightmatica.bad("The selection is in another dimension.");
            return null;
        }
        if (Selection.sizeX() > 65535 || Selection.sizeZ() > 65535) {
            Nightmatica.bad("A side is longer than 65,535 blocks - split the area into two saves.");
            return null;
        }
        if (name == null || name.isBlank()) name = "area-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(new java.util.Date());
        List<CaptureJob.Output> outs = CaptureJob.outputsFor(name, formats);
        CaptureJob job = new CaptureJob(name, Selection.min(), Selection.max(), outs, clip -> {
            for (CaptureJob.Output o : outs) Library.remember(o.path(), clip);
        });
        JobManager.start(job);
        StringBuilder sb = new StringBuilder();
        for (CaptureJob.Output o : outs) sb.append(sb.isEmpty() ? "" : ", ").append(o.path().getFileName());
        Nightmatica.msg("Saving " + Fmt.num(Selection.volume()) + " blocks → " + sb
                + (mc.getSingleplayerServer() != null ? "" : " (reading loaded chunks; unloaded ones are waited for)"));
        return job;
    }

    public static void load(Path file, boolean atOriginal) {
        if (file == null || !Files.isRegularFile(file)) {
            Nightmatica.bad("File not found.");
            return;
        }
        JobManager.start(new TaskJob<Clip>("Load " + file.getFileName(), job -> {
            Clip c = Formats.read(file, job, Nightmatica.pool(), NmConfig.get().threads());
            job.setResult(Fmt.dims(c.sizeX, c.sizeY, c.sizeZ) + ", " + c.palette.size() + " block types");
            return c;
        }, clip -> place(clip, file, atOriginal)));
    }

    private static void place(Clip clip, Path file, boolean atOriginal) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        Library.remember(file, clip);
        BlockPos at;
        String where;
        String dim = MC.dim(mc.level);
        if (atOriginal && clip.meta.hasOrigin && (clip.meta.dimension.isEmpty() || clip.meta.dimension.equals(dim))) {
            at = new BlockPos(clip.meta.originX, clip.meta.originY, clip.meta.originZ);
            where = "at its original position";
        } else {
            at = mc.player.blockPosition();
            where = "at your feet";
        }
        placement = new Placement(clip, file, at);
        edited = false;
        int unknown = dev.nightmatica.io.StateCodec.unknownStates;
        Nightmatica.good("Loaded " + clip.meta.name + " (" + Fmt.dims(clip.sizeX, clip.sizeY, clip.sizeZ) + ") " + where
                + ". Move it in the menu, then Paste." + (unknown > 0 ? " " + unknown + " unknown block types became air." : ""));
    }

    public static void unload() {
        placement = null;
    }

    public static PasteJob paste(PasteJob.Mode forced) {
        if (placement == null) {
            Nightmatica.bad("Nothing loaded. Pick a schematic in the menu (Library) or /nightmatica load <name>.");
            return null;
        }
        if (JobManager.busy(PasteJob.class)) {
            Nightmatica.bad("A paste is already running. /nightmatica cancel stops it.");
            return null;
        }
        if (forced == null && serverPasteAvailable() && edited) {
            Nightmatica.msg("Saving your swapped blocks to a new file first, then it is sent to the server.");
            saveCopy(() -> paste(null));
            return null;
        }
        if (forced == null && serverPasteAvailable()) {
            if (JobManager.busy(dev.nightmatica.net.ServerJob.class)) {
                Nightmatica.bad("A server upload/paste is already running.");
                return null;
            }
            serverPaste();
            return null;
        }
        PasteJob.Mode m = forced != null ? forced : PasteJob.autoMode();
        String why = PasteJob.blocker(m);
        if (why != null) {
            Nightmatica.bad(why);
            return null;
        }
        var world = Minecraft.getInstance().level;
        if (placement.min().getY() > MC.maxY(world) || placement.max().getY() < MC.minY(world)) {
            Nightmatica.bad("The placement is completely " + (placement.max().getY() < MC.minY(world) ? "below" : "above") + " the world. Move it first.");
            return null;
        }
        PasteJob j = new PasteJob(placement, m, false, null);
        JobManager.start(j);
        String modeName = switch (m) {
            case DIRECT -> "direct world writes";
            case COMMANDS -> "/fill commands";
            case WORLDEDIT -> "WorldEdit" + (dev.nightmatica.util.Cmd.fawe() ? " (FAWE)" : "") + " + /fill commands";
        };
        Nightmatica.msg("Pasting " + placement.name + " using " + modeName + ". /nightmatica undo reverts it.");
        return j;
    }

    /** FAWE-Night on this server, paste permission, and the setting turned on? */
    public static boolean serverPasteAvailable() {
        var b = dev.nightmatica.net.NightNet.backend();
        return b != null && b.canPaste() && NmConfig.get().serverPaste && placement != null && placement.file != null
                && java.nio.file.Files.isRegularFile(placement.file);
    }

    /** Uploads (if needed) and pastes the current placement server-side through FAWE. */
    public static void serverPaste() {
        Placement p = placement;
        Minecraft mc = Minecraft.getInstance();
        if (p == null || mc.level == null) return;
        NmConfig c = NmConfig.get();
        int flags = (c.writesAir() ? dev.nightmatica.net.NightNet.F_AIR : 0) | (c.pasteEntities ? dev.nightmatica.net.NightNet.F_ENTITIES : 0);
        int mirror = switch (p.mirror) {
            case FRONT_BACK -> 1;
            case LEFT_RIGHT -> 2;
            default -> 0;
        };
        var params = new dev.nightmatica.net.ServerJob.Params(MC.dim(mc.level),
                p.origin.getX(), p.origin.getY(), p.origin.getZ(), p.rotation.ordinal(), mirror, flags);
        JobManager.start(new dev.nightmatica.net.ServerJob("Server paste: " + p.name, p.file, dev.nightmatica.net.NightNet.ACT_PASTE, params));
        if (!c.fullReplace && (c.fluidMode != 0 || c.replaceMode != 0)) Nightmatica.warn("Server pastes ignore the Fluids and Replace settings.");
        Nightmatica.msg("Pasting " + p.name + " on the server through NightmaticaSRV (no chat commands). /nightmatica undo reverts it.");
    }

    /** Uploads a schematic to the server's FAWE schematics folder (action STORE or LOAD into the FAWE clipboard). */
    public static void upload(Path file, boolean loadClipboard) {
        var b = dev.nightmatica.net.NightNet.backend();
        if (b == null) { Nightmatica.bad("This server does not run NightmaticaSRV."); return; }
        if (!b.canUpload()) { Nightmatica.bad("You don't have permission to upload here (fawenight.upload)."); return; }
        JobManager.start(new dev.nightmatica.net.ServerJob("Upload: " + file.getFileName(), file,
                loadClipboard ? dev.nightmatica.net.NightNet.ACT_LOAD : dev.nightmatica.net.NightNet.ACT_STORE, null));
    }

    public static void undo() {
        if (dev.nightmatica.net.NightNet.available() && dev.nightmatica.net.NightNet.serverUndos > 0) {
            dev.nightmatica.net.NightNet.undo();
            Nightmatica.msg("Asked NightmaticaSRV to undo the last server paste...");
            return;
        }
        if (JobManager.busy(PasteJob.class)) {
            Nightmatica.bad("Wait for the running paste to finish (or cancel it) first.");
            return;
        }
        if (UndoStack.peek() != null && !UndoStack.peek().ready.getAsBoolean()) {
            Nightmatica.bad("The stopped paste is still finishing. Try again in a second.");
            return;
        }
        UndoStack.Record r = UndoStack.pop();
        if (r == null) {
            Nightmatica.bad("Nothing to undo.");
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !MC.dim(mc.level).equals(r.dimension)) {
            UndoStack.push(r);
            Nightmatica.bad("That paste was in " + r.dimension + ". Go there to undo it.");
            return;
        }
        String why = PasteJob.blocker(PasteJob.autoMode());
        if (why != null) {
            UndoStack.push(r);
            Nightmatica.bad(why);
            return;
        }
        JobManager.start(PasteJob.undoJob(r));
        Nightmatica.msg("Undoing paste of " + r.label + "...");
    }

    public static void convert(Path file, Formats.Format to) {
        convert(file, List.of(to));
    }

    /** Where a converted copy of {@code file} goes: next to it inside the Nightmatica folder, else into the Nightmatica folder. */
    public static Path convertTarget(Path file, Formats.Format to) {
        Path base = file.toAbsolutePath().normalize();
        Path dir = Nightmatica.schematicsDir().toAbsolutePath().normalize();
        Path target = base.startsWith(dir) && !Library.isKeptCopy(base) ? base : dir.resolve(file.getFileName().toString());
        return Formats.withFormat(target, to);
    }

    /** Converts one file into one or more formats, reading it only once. */
    public static void convert(Path file, List<Formats.Format> targets) {
        if (file == null || !Files.isRegularFile(file)) { Nightmatica.bad("File not found."); return; }
        List<Formats.Format> tos = new ArrayList<>();
        for (Formats.Format f : targets) if (!convertTarget(file, f).equals(file.toAbsolutePath().normalize())) tos.add(f);
        if (tos.isEmpty()) { Nightmatica.bad("It is already in that format."); return; }
        StringBuilder exts = new StringBuilder();
        for (Formats.Format f : tos) exts.append(exts.isEmpty() ? "" : " + ").append(f.ext);
        JobManager.start(new TaskJob<List<Path>>("Convert " + file.getFileName() + " → " + exts, job -> {
            NmConfig cfg = NmConfig.get();
            Clip c = Formats.read(file, job, Nightmatica.pool(), cfg.threads());
            if (c.meta.preview == null) dev.nightmatica.schematic.Preview.compute(c, 128);
            if (c.meta.nonAir < 0) c.meta.nonAir = c.countNonAir();
            List<Path> outs = new ArrayList<>();
            long bytes = 0;
            for (Formats.Format to : tos) {
                Path out = convertTarget(file, to);
                if (to != Formats.Format.NIGHTMATIC && c.volume() > Integer.MAX_VALUE - 64) {
                    Nightmatica.warn("Skipped " + to.ext + ": " + Fmt.num(c.volume()) + " blocks is more than that format can hold.");
                    continue;
                }
                Formats.write(c, out, to, job, Nightmatica.pool(), cfg.compressionLevel(to == Formats.Format.NIGHTMATIC), cfg.threads());
                Library.remember(out, c);
                outs.add(out);
                bytes += Files.size(out);
            }
            job.setResult(outs.size() + " file(s), " + Fmt.bytes(bytes));
            return outs;
        }, ps -> {
            Library.invalidate();
            StringBuilder sb = new StringBuilder();
            for (Path p : ps) sb.append(sb.isEmpty() ? "" : ", ").append(p.getFileName());
            if (!ps.isEmpty()) Nightmatica.good("Converted " + file.getFileName() + " → " + sb);
        }));
    }

    /** Fills the selection with air (undoable), using the same paste engine. */
    public static PasteJob clearArea() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return null;
        if (!Selection.complete()) { Nightmatica.bad("Select the area to clear first."); return null; }
        if (!Selection.dimension.equals(MC.dim(mc.level))) { Nightmatica.bad("The selection is in another dimension."); return null; }
        if (JobManager.busy(PasteJob.class)) { Nightmatica.bad("A paste is already running."); return null; }
        PasteJob.Mode m = PasteJob.autoMode();
        String why = PasteJob.blocker(m);
        if (why != null) { Nightmatica.bad(why); return null; }
        dev.nightmatica.schematic.BlockPalette pal = dev.nightmatica.schematic.BlockPalette.ofRaw(
                List.of(net.minecraft.world.level.block.Blocks.AIR.defaultBlockState()));
        Clip air = new Clip(Selection.sizeX(), Selection.sizeY(), Selection.sizeZ(), 0, 0, 0, pal);
        air.meta.name = "selection";
        PasteJob j = new PasteJob(new Placement(air, null, Selection.min()), m, false, null, true);
        JobManager.start(j);
        Nightmatica.msg("Clearing " + Fmt.num(Selection.volume()) + " blocks. Undo puts them back.");
        return j;
    }

    public static void verify() {
        if (placement == null) { Nightmatica.bad("Load and place a schematic first."); return; }
        for (Job j : JobManager.active()) if (j instanceof dev.nightmatica.paste.VerifyJob) { Nightmatica.bad("A verify is already running."); return; }
        JobManager.start(new dev.nightmatica.paste.VerifyJob(placement, NmConfig.get().writesAir()));
    }

    /** True once a block of the loaded schematic was swapped and the file on disk no longer matches. */
    public static boolean edited;

    /** Swaps one kind of block for another in the loaded schematic (the file stays as it is). Stairs keep facing the same way. */
    public static boolean swap(net.minecraft.world.level.block.Block from, net.minecraft.world.level.block.Block to) {
        Placement p = placement;
        if (p == null) { Nightmatica.bad("Load a schematic first."); return false; }
        if (from == to) return false;
        if (JobManager.busy(PasteJob.class)) { Nightmatica.bad("Wait for the running paste to finish first."); return false; }
        Clip old = p.clip;
        var pal = new dev.nightmatica.schematic.BlockPalette();
        int n = old.palette.size();
        int[] remap = new int[n];
        boolean[] changed = new boolean[n];
        for (int i = 0; i < n; i++) {
            var s = old.palette.get(i);
            changed[i] = s.getBlock() == from;
            remap[i] = pal.idOf(changed[i] ? to.withPropertiesOf(s) : s);
        }
        // a new clip, so that anything still reading the old one is not disturbed
        Clip c = new Clip(old.sizeX, old.sizeY, old.sizeZ, old.offX, old.offY, old.offZ, pal);
        for (int i = 0; i < c.sections.length; i++) if (old.sections[i] != null) c.sections[i] = old.sections[i].remap(remap);
        for (var e : old.blockEntities.long2ObjectEntrySet()) {
            long k = e.getLongKey();
            int id = old.get(Clip.keyX(k), Clip.keyY(k), Clip.keyZ(k));
            if (id >= n || !changed[id]) c.blockEntities.put(k, e.getValue());
        }
        c.entities.addAll(old.entities);
        c.meta = old.meta.copy();
        c.meta.preview = null;
        c.meta.nonAir = -1;
        Placement q = new Placement(c, p.file, p.origin);
        q.rotation = p.rotation;
        q.mirror = p.mirror;
        placement = q;
        edited = true;
        dev.nightmatica.paste.VerifyJob.last = null;
        Nightmatica.good("Swapped " + from.getName().getString() + " for " + to.getName().getString() + ".");
        return true;
    }

    /** Writes the loaded schematic, swaps included, next to the original under a new name. */
    public static void saveCopy() { saveCopy(null); }

    private static void saveCopy(Runnable then) {
        Placement p = placement;
        if (p == null) { Nightmatica.bad("Load a schematic first."); return; }
        Clip c = p.clip;
        Formats.Format f = p.file == null || Formats.of(p.file) == null ? Formats.Format.NIGHTMATIC : Formats.of(p.file);
        String base = p.file == null ? p.name : p.file.getFileName().toString().substring(0, p.file.getFileName().toString().length() - f.ext.length());
        Path out = Nightmatica.schematicsDir().resolve(base + "-edited" + f.ext);
        for (int i = 2; Files.exists(out); i++) out = Nightmatica.schematicsDir().resolve(base + "-edited" + i + f.ext);
        Path target = out;
        JobManager.start(new TaskJob<Path>("Save copy " + target.getFileName(), job -> {
            NmConfig cfg = NmConfig.get();
            dev.nightmatica.schematic.Preview.compute(c, 128);
            c.meta.nonAir = c.countNonAir();
            Formats.write(c, target, f, job, Nightmatica.pool(), cfg.compressionLevel(f == Formats.Format.NIGHTMATIC), cfg.threads());
            Library.remember(target, c);
            job.setResult(Fmt.bytes(Files.size(target)));
            return target;
        }, x -> {
            Library.invalidate();
            Nightmatica.good("Saved " + x.getFileName() + ".");
            Placement now = placement;
            if (now == null || now.clip != c) return;
            Placement q = new Placement(c, x, now.origin);
            q.rotation = now.rotation;
            q.mirror = now.mirror;
            placement = q;
            edited = false;
            if (then != null) then.run();
        }));
    }

    /** How many of a block the player carries. */
    public static int carried(net.minecraft.world.level.block.Block b) {
        var pl = Minecraft.getInstance().player;
        if (pl == null) return 0;
        var item = b.asItem();
        if (item == net.minecraft.world.item.Items.AIR) return 0;
        int n = 0;
        var inv = pl.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) if (inv.getItem(i).getItem() == item) n += inv.getItem(i).getCount();
        return n;
    }

    /** Block counts of the loaded schematic, most common first. */
    public record Material(net.minecraft.world.level.block.Block block, long count) {}

    public static void materials(java.util.function.Consumer<List<Material>> done) {
        if (placement == null) { Nightmatica.bad("Load a schematic first."); return; }
        Clip c = placement.clip;
        JobManager.start(new TaskJob<List<Material>>("Material list · " + placement.name, job -> {
            job.begin("Counting blocks", 1);
            long[] perState = c.histogram();
            java.util.Map<net.minecraft.world.level.block.Block, Long> per = new java.util.HashMap<>();
            for (int i = 0; i < perState.length; i++) {
                if (perState[i] == 0) continue;
                var st = c.palette.get(i);
                if (st.isAir()) continue;
                per.merge(st.getBlock(), perState[i], Long::sum);
            }
            List<Material> l = new ArrayList<>();
            per.forEach((b, n) -> l.add(new Material(b, n)));
            l.sort((a, b) -> Long.compare(b.count(), a.count()));
            job.setResult(l.size() + " block types");
            return l;
        }, done));
    }

    /** Converts every file of one source folder (e.g. all your Litematica schematics) into the Nightmatica folder. */
    public static void convertAll(Library.Source src, Formats.Format to) {
        List<Library.Entry> list = Library.scan(src);
        list.removeIf(e -> e.format() == to && src == Library.Source.NIGHTMATICA);
        if (list.isEmpty()) {
            Nightmatica.bad("No schematics found in " + src.dir());
            return;
        }
        JobManager.start(new TaskJob<Integer>("Convert " + list.size() + " " + src.label + " files → " + to.ext, job -> {
            NmConfig cfg = NmConfig.get();
            int ok = 0, i = 0;
            for (Library.Entry e : list) {
                job.detail(++i + "/" + list.size() + ": " + e.path().getFileName());
                String sub = e.folder().isEmpty() ? "" : e.folder() + "/";
                Path out = Nightmatica.schematicsDir().resolve(src == Library.Source.NIGHTMATICA ? sub : src.label.toLowerCase() + "/" + sub)
                        .resolve(e.name() + to.ext);
                if (Files.exists(out)) continue;
                try {
                    Clip c = Formats.read(e.path(), job, Nightmatica.pool(), cfg.threads());
                    if (c.meta.preview == null) dev.nightmatica.schematic.Preview.compute(c, 128);
                    if (c.meta.nonAir < 0) c.meta.nonAir = c.countNonAir();
                    Formats.write(c, out, to, job, Nightmatica.pool(), cfg.compressionLevel(to == Formats.Format.NIGHTMATIC), cfg.threads());
                    ok++;
                } catch (java.util.concurrent.CancellationException ce) {
                    throw ce;
                } catch (Exception ex) {
                    Nightmatica.LOG.warn("Could not convert {}", e.path(), ex);
                }
            }
            job.setResult(ok + " of " + list.size() + " converted");
            return ok;
        }, n -> Nightmatica.good("Converted " + n + " of " + list.size() + " " + src.label + " schematics into " + Nightmatica.schematicsDir().getFileName() + "/")));
    }

    public static boolean delete(Path p) {
        try {
            Files.deleteIfExists(p);
            return true;
        } catch (Exception e) {
            Nightmatica.bad("Could not delete: " + e.getMessage());
            return false;
        }
    }

    public static Path rename(Path p, String newName) {
        Formats.Format f = Formats.of(p);
        String clean = newName.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (clean.isEmpty() || f == null) return null;
        Path to = p.resolveSibling(clean + f.ext);
        try {
            if (Files.exists(to)) { Nightmatica.bad("A file with that name already exists."); return null; }
            Files.move(p, to);
            return to;
        } catch (Exception e) {
            Nightmatica.bad("Could not rename: " + e.getMessage());
            return null;
        }
    }

    public static void openFolder(Path dir) {
        try {
            Files.createDirectories(dir);
            MC.openPath(dir);
        } catch (Exception e) {
            Nightmatica.bad("Could not open folder: " + e.getMessage());
        }
    }

    /** True while a capture that may teleport the player (Auto-Tour) is running. */
    public static boolean tourRunning() {
        return NmConfig.get().autoTour && captureRunning() != null;
    }

    public static Job captureRunning() {
        for (Job j : JobManager.active()) if (j instanceof CaptureJob) return j;
        return null;
    }
}
