package dev.nightmatica.srv.cmd;

import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardWriter;
import com.sk89q.worldedit.math.BlockVector3;
import dev.nightmatica.srv.NightmaticaSRV;
import dev.nightmatica.srv.SchemUpgrader;
import dev.nightmatica.srv.format.NightFormats;
import dev.nightmatica.srv.format.NightmaticReader;
import dev.nightmatica.srv.net.Proto;
import dev.nightmatica.srv.paste.PasteService;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/** /nightmaticasrv (/fn) - schematic QOL on top of FAWE. */
public final class NightCommand implements TabExecutor {
    private final NightmaticaSRV plugin;
    private static final List<String> SUBS = List.of("help", "list", "info", "load", "paste", "preview", "convert",
            "uploads", "purge", "undo", "stats", "optimize", "upgrade", "reload");

    public NightCommand(NightmaticaSRV plugin) { this.plugin = plugin; }

    private static void m(CommandSender s, String mm) { NightmaticaSRV.msg(s, mm); }

    private boolean need(CommandSender s, String perm) {
        if (s.hasPermission(perm)) return true;
        m(s, "<red>You need <white>" + perm + "</white>.");
        return false;
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        String sub = a.length == 0 ? "help" : a[0].toLowerCase(Locale.ROOT);
        Player p = s instanceof Player pl ? pl : null;
        boolean admin = s.hasPermission("nightmatica.admin");
        switch (sub) {
            case "list" -> { if (need(s, "nightmatica.use")) list(s, p, a); }
            case "info" -> {
                if (!need(s, "nightmatica.use") || a.length < 2) { usage(s, "info <file>"); return true; }
                File f = file(s, p, a[1], admin);
                if (f != null) Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> info(s, f));
            }
            case "load" -> {
                if (p == null || !need(s, "nightmatica.use") || a.length < 2) { usage(s, "load <file>"); return true; }
                File f = file(s, p, a[1], admin);
                if (f != null) plugin.pastes.loadToClipboard(p, f, (ok, msg) -> { if (!ok) NightmaticaSRV.msg(p, "<red>" + NightmaticaSRV.esc(msg)); }, x -> {});
            }
            case "paste" -> {
                if (p == null || !need(s, "nightmatica.paste") || a.length < 2) { usage(s, "paste <file> [-a air] [-e entities] [-b biomes] [-o original spot] [-r <turns>] [-mx|-mz]"); return true; }
                File f = file(s, p, a[1], admin);
                if (f == null) return true;
                int flags = 0, rot = 0, mirror = 0;
                for (int i = 2; i < a.length; i++) {
                    switch (a[i].toLowerCase(Locale.ROOT)) {
                        case "-a" -> flags |= Proto.F_AIR;
                        case "-e" -> flags |= Proto.F_ENTITIES;
                        case "-b" -> flags |= Proto.F_BIOMES;
                        case "-o" -> flags |= Proto.F_AT_ORIGIN;
                        case "-mx" -> mirror = 1;
                        case "-mz" -> mirror = 2;
                        case "-r" -> { if (i + 1 < a.length) rot = parseInt(a[++i], 0) & 3; }
                        default -> {}
                    }
                }
                Location l = p.getLocation();
                Proto.PasteParams pp = new Proto.PasteParams(p.getWorld().getKey().toString(), l.getBlockX(), l.getBlockY(), l.getBlockZ(), rot, mirror, flags);
                m(s, "<gray>Pasting <white>" + NightmaticaSRV.esc(f.getName()) + "</white> server-side…");
                plugin.pastes.paste(p, f, pp, (ok, msg) -> {}, x -> {});
            }
            case "preview" -> {
                if (p == null || !need(s, "nightmatica.use") || a.length < 2) { usage(s, "preview <file>"); return true; }
                File f = file(s, p, a[1], admin);
                if (f != null) Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> preview(p, f));
            }
            case "convert" -> {
                if (!need(s, "nightmatica.use") || a.length < 3) { usage(s, "convert <file> <schem|nightmatic|litematic>"); return true; }
                File f = file(s, p, a[1], admin);
                if (f != null) Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> convert(s, f, a[2]));
            }
            case "uploads" -> {
                if (!need(s, "nightmatica.upload")) return true;
                UUID who = p == null ? null : p.getUniqueId();
                if (a.length > 1 && admin) {
                    var op = Bukkit.getOfflinePlayerIfCached(a[1]);
                    if (op != null) who = op.getUniqueId();
                }
                List<File> l = plugin.uploads.list(who);
                if (l.isEmpty()) { m(s, "<gray>No uploads."); return true; }
                m(s, "<white>" + l.size() + " upload(s):");
                for (File f : l.subList(0, Math.min(15, l.size()))) entry(s, plugin.conf.uploadFolder + "/" + f.getName(), f);
            }
            case "purge" -> {
                if (!need(s, "nightmatica.admin") || a.length < 2) { usage(s, "purge <days>"); return true; }
                int days = Math.max(0, parseInt(a[1], 30));
                Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                    int n = plugin.uploads.purge(days);
                    NightmaticaSRV.sync(() -> m(s, "<green>Deleted " + n + " upload(s) older than " + days + " day(s)."));
                });
            }
            case "undo" -> { if (p != null && need(s, "nightmatica.paste")) plugin.pastes.undo(p, (ok, msg) -> {}); }
            case "stats" -> stats(s);
            case "optimize" -> {
                if (!need(s, "nightmatica.admin")) return true;
                if (a.length > 1) {
                    boolean on = a[1].equalsIgnoreCase("on") || a[1].equalsIgnoreCase("true");
                    plugin.getConfig().set("optimizer.enabled", on);
                    plugin.saveConfig();
                    plugin.reloadConf();
                    plugin.optimizer.start();
                }
                m(s, "Optimizer is " + (plugin.optimizer.enabled() ? "<green>on" : "<red>off") + "<gray> (/fn optimize on|off)");
            }
            case "upgrade" -> {
                if (!need(s, "nightmatica.admin")) return true;
                m(s, "<gray>Scanning the schematics folder…");
                Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> SchemUpgrader.run(plugin, s));
            }
            case "reload" -> {
                if (!need(s, "nightmatica.admin")) return true;
                plugin.reloadConf();
                plugin.optimizer.start();
                for (Player pl : Bukkit.getOnlinePlayers()) if (plugin.net.hasMod(pl)) plugin.net.sendHello(pl);
                m(s, "<green>Reloaded.");
            }
            default -> help(s, label);
        }
        return true;
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return def; }
    }

    private static void usage(CommandSender s, String u) { m(s, "<gray>Usage: <white>/fn " + NightmaticaSRV.esc(u)); }

    private void help(CommandSender s, String label) {
        m(s, "<white>NightmaticaSRV " + plugin.getPluginMeta().getVersion() + "</white> <gray>- also adds .nightmatic and .litematic to //schem");
        String[][] rows = {
                {"list [page] [filter]", "schematics, newest first (click to paste)"},
                {"info <file>", "size, blocks, entities (instant for .nightmatic)"},
                {"load <file>", "fast load into your clipboard"},
                {"paste <file> [-a -e -b -o -r n -mx -mz]", "paste server-side at your feet"},
                {"preview <file>", "show the outline where it would paste"},
                {"convert <file> <format>", "schem / nightmatic / litematic"},
                {"uploads | purge <days>", "files uploaded from the Nightmatica mod"},
                {"undo", "undo your last paste (same as //undo)"},
                {"stats | optimize [on|off] | upgrade | reload", "admin"},
        };
        for (String[] r : rows) s.sendMessage(NightmaticaSRV.mm(" <aqua>/" + label + " " + NightmaticaSRV.esc(r[0]) + "</aqua> <dark_gray>-</dark_gray> <gray>" + r[1]));
    }

    private File file(CommandSender s, Player p, String name, boolean admin) {
        File f = NightmaticaSRV.resolve(p == null ? null : p.getUniqueId(), name, admin || p == null);
        if (f == null || !f.isFile()) {
            m(s, "<red>No schematic named <white>" + NightmaticaSRV.esc(name) + "</white>. <gray>Try /fn list");
            return null;
        }
        return f;
    }

    private static final Set<String> EXT = Set.of(".schem", ".schematic", ".nightmatic", ".litematic");

    private static boolean isSchematic(Path p) {
        String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
        int d = n.lastIndexOf('.');
        return d > 0 && EXT.contains(n.substring(d));
    }

    private List<Path> schematics(Player p, boolean admin) {
        Path base = admin || p == null ? NightmaticaSRV.schematicsDir() : NightmaticaSRV.playerDir(p.getUniqueId());
        List<Path> out = new ArrayList<>();
        try (Stream<Path> st = Files.walk(base, 4)) {
            st.filter(Files::isRegularFile).filter(NightCommand::isSchematic)
                    .filter(x -> !base.relativize(x).toString().replace('\\', '/').startsWith("."))
                    .filter(x -> !base.relativize(x).toString().replace('\\', '/').contains("/."))
                    .forEach(out::add);
        } catch (IOException ignored) {}
        out.sort(Comparator.comparingLong((Path x) -> x.toFile().lastModified()).reversed());
        return out;
    }

    private void list(CommandSender s, Player p, String[] a) {
        boolean admin = s.hasPermission("nightmatica.admin");
        int page = a.length > 1 ? Math.max(1, parseInt(a[1], 1)) : 1;
        String filter = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : (a.length > 1 && parseInt(a[1], -1) < 0 ? a[1].toLowerCase(Locale.ROOT) : null);
        if (filter != null && parseInt(a[1], -1) < 0) page = 1;
        int pg = page;
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            Path base = admin || p == null ? NightmaticaSRV.schematicsDir() : NightmaticaSRV.playerDir(p.getUniqueId());
            List<Path> all = schematics(p, admin);
            if (filter != null) all.removeIf(x -> !x.getFileName().toString().toLowerCase(Locale.ROOT).contains(filter));
            int per = 10, pages = Math.max(1, (all.size() + per - 1) / per), cur = Math.min(pg, pages);
            List<Path> show = all.subList((cur - 1) * per, Math.min(all.size(), cur * per));
            NightmaticaSRV.sync(() -> {
                m(s, "<white>" + all.size() + " schematic(s)</white> <gray>page " + cur + "/" + pages);
                for (Path x : show) entry(s, base.relativize(x).toString().replace('\\', '/'), x.toFile());
                if (cur < pages) s.sendMessage(NightmaticaSRV.mm(" <click:run_command:'/fn list " + (cur + 1) + (filter == null ? "" : " " + NightmaticaSRV.esc(filter)) + "'><aqua>[next page »]</aqua></click>"));
            });
        });
    }

    private void entry(CommandSender s, String rel, File f) {
        String e = NightmaticaSRV.esc(rel);
        long age = (System.currentTimeMillis() - f.lastModified()) / 60_000;
        String when = age < 60 ? age + "m" : age < 2880 ? (age / 60) + "h" : (age / 1440) + "d";
        s.sendMessage(NightmaticaSRV.mm(" <hover:show_text:'<gray>" + NightmaticaSRV.bytes(f.length()) + ", " + when + " ago'><white>" + e + "</white></hover>"
                + " <dark_gray>" + NightmaticaSRV.bytes(f.length()) + "</dark_gray>"
                + " <click:suggest_command:'/fn paste " + e + "'><aqua>[paste]</aqua></click>"
                + " <click:run_command:'/fn load " + e + "'><aqua>[load]</aqua></click>"
                + " <click:run_command:'/fn info " + e + "'><gray>[info]</gray></click>"));
    }

    private void info(CommandSender s, File f) {
        try {
            String n = f.getName().toLowerCase(Locale.ROOT);
            String text;
            if (n.endsWith(".nightmatic")) {
                NightmaticReader.Header h = NightmaticReader.readHeader(f.toPath());
                int[] z = h.size();
                text = "<white>" + NightmaticaSRV.esc(f.getName()) + "</white> <gray>.nightmatic\n"
                        + " <gray>Size <white>" + z[0] + " x " + z[1] + " x " + z[2] + "</white> (" + String.format("%,d", (long) z[0] * z[1] * z[2]) + " volume)\n"
                        + " <gray>Blocks <white>" + (h.nonAir() < 0 ? "?" : String.format("%,d", h.nonAir())) + "</white>, palette " + h.paletteSize()
                        + ", block entities " + h.blockEntities() + ", entities " + h.entities() + "\n"
                        + " <gray>Name <white>" + NightmaticaSRV.esc(h.name()) + "</white> by <white>" + NightmaticaSRV.esc(h.author()) + "</white>"
                        + (h.hasOrigin() ? ", original corner " + h.origin()[0] + " " + h.origin()[1] + " " + h.origin()[2] : "");
            } else {
                long t0 = System.currentTimeMillis();
                Clipboard cb = NightFormats.load(f);
                BlockVector3 d = cb.getDimensions();
                int ents = cb.getEntities().size();
                text = "<white>" + NightmaticaSRV.esc(f.getName()) + "</white>\n <gray>Size <white>" + d.x() + " x " + d.y() + " x " + d.z()
                        + "</white>, entities " + ents + ", " + NightmaticaSRV.bytes(f.length()) + " (read in " + (System.currentTimeMillis() - t0) + " ms)";
                cb.close();
            }
            String t = text;
            NightmaticaSRV.sync(() -> m(s, t));
        } catch (Exception e) {
            NightmaticaSRV.sync(() -> m(s, "<red>Could not read it: " + NightmaticaSRV.esc(String.valueOf(e.getMessage()))));
        }
    }

    private void convert(CommandSender s, File f, String to) {
        try {
            ClipboardFormat fmt = switch (to.toLowerCase(Locale.ROOT)) {
                case "nightmatic", "nm" -> NightFormats.NIGHTMATIC;
                case "litematic", "lm" -> NightFormats.LITEMATIC;
                case "schem", "sponge", "schematic" -> {
                    ClipboardFormat x = ClipboardFormats.findByAlias("sponge.3");
                    if (x == null) x = ClipboardFormats.findByAlias("fast.3");
                    if (x == null) x = ClipboardFormats.findByAlias("sponge");
                    if (x == null) x = ClipboardFormats.findByExtension("schem");
                    yield x;
                }
                default -> ClipboardFormats.findByAlias(to);
            };
            if (fmt == null) { NightmaticaSRV.sync(() -> m(s, "<red>Unknown format " + NightmaticaSRV.esc(to))); return; }
            long t0 = System.currentTimeMillis();
            Clipboard cb = NightFormats.load(f);
            String base = f.getName().replaceFirst("\\.[^.]+$", "");
            File out = new File(f.getParentFile(), base + "." + fmt.getPrimaryFileExtension());
            if (out.equals(f)) out = new File(f.getParentFile(), base + "-converted." + fmt.getPrimaryFileExtension());
            File part = new File(out.getPath() + ".part");
            try (OutputStream o = new BufferedOutputStream(new FileOutputStream(part), 1 << 20);
                 ClipboardWriter w = fmt.getWriter(o)) {
                w.write(cb);
            }
            cb.close();
            Files.move(part.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            File done = out;
            long ms = System.currentTimeMillis() - t0;
            NightmaticaSRV.sync(() -> m(s, "<green>Wrote <white>" + NightmaticaSRV.esc(done.getName()) + "</white> (" + NightmaticaSRV.bytes(done.length()) + ") in " + ms + " ms."));
        } catch (Exception e) {
            NightmaticaSRV.sync(() -> m(s, "<red>Convert failed: " + NightmaticaSRV.esc(String.valueOf(e.getMessage()))));
        }
    }

    private void preview(Player p, File f) {
        int[] size;
        try {
            if (f.getName().toLowerCase(Locale.ROOT).endsWith(".nightmatic")) size = NightmaticReader.readHeader(f.toPath()).size();
            else {
                Clipboard cb = PasteService.load(f);
                BlockVector3 d = cb.getDimensions();
                size = new int[]{d.x(), d.y(), d.z()};
                cb.close();
            }
        } catch (Exception e) {
            NightmaticaSRV.sync(() -> m(p, "<red>Could not read it: " + NightmaticaSRV.esc(String.valueOf(e.getMessage()))));
            return;
        }
        int[] z = size;
        NightmaticaSRV.sync(() -> {
            Location o = p.getLocation().getBlock().getLocation();
            m(p, "<gray>Outline of <white>" + NightmaticaSRV.esc(f.getName()) + "</white> (" + z[0] + "x" + z[1] + "x" + z[2] + ") for 15 s.");
            BukkitTask[] t = new BukkitTask[1];
            int[] runs = {0};
            t[0] = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
                if (!p.isOnline() || ++runs[0] > 30) { t[0].cancel(); return; }
                outline(p, o, z[0], z[1], z[2]);
            }, 0L, 10L);
        });
    }

    /** Particles along the 12 box edges, only visible to that player, capped at ~600 per pulse. */
    private static void outline(Player p, Location o, int sx, int sy, int sz) {
        double step = Math.max(1, (sx + sy + sz) * 4 / 600.0);
        double x0 = o.getX(), y0 = o.getY(), z0 = o.getZ(), x1 = x0 + sx, y1 = y0 + sy, z1 = z0 + sz;
        double[][] edges = {
                {x0, y0, z0, x1, y0, z0}, {x0, y1, z0, x1, y1, z0}, {x0, y0, z1, x1, y0, z1}, {x0, y1, z1, x1, y1, z1},
                {x0, y0, z0, x0, y1, z0}, {x1, y0, z0, x1, y1, z0}, {x0, y0, z1, x0, y1, z1}, {x1, y0, z1, x1, y1, z1},
                {x0, y0, z0, x0, y0, z1}, {x1, y0, z0, x1, y0, z1}, {x0, y1, z0, x0, y1, z1}, {x1, y1, z0, x1, y1, z1}};
        for (double[] e : edges) {
            double len = Math.max(Math.abs(e[3] - e[0]), Math.max(Math.abs(e[4] - e[1]), Math.abs(e[5] - e[2])));
            for (double d = 0; d <= len; d += step) {
                double t = len == 0 ? 0 : d / len;
                p.spawnParticle(Particle.END_ROD, e[0] + (e[3] - e[0]) * t, e[1] + (e[4] - e[1]) * t, e[2] + (e[5] - e[2]) * t, 1, 0, 0, 0, 0);
            }
        }
    }

    private void stats(CommandSender s) {
        var o = plugin.optimizer;
        double[] tps = Bukkit.getTPS();
        m(s, "<white>Stats</white>\n"
                + " <gray>MSPT <white>" + String.format("%.1f", Bukkit.getAverageTickTime()) + "</white>, TPS <white>" + String.format("%.1f", tps[0]) + "</white>\n"
                + " <gray>Optimizer " + (o.enabled() ? "<green>on</green>" : "<red>off</red>") + "<gray>: send distance lowered by <white>" + o.penalty()
                + "</white>, " + o.adjustments + " adjustment(s), " + o.preloaded + " chunk(s) preloaded\n"
                + " <gray>Pastes <white>" + plugin.pastes.totalPastes.get() + "</white> (" + String.format("%,d", plugin.pastes.totalBlocks.get()) + " blocks), running "
                + plugin.pastes.running() + ", queued " + plugin.pastes.queued() + "\n"
                + " <gray>Paste cache <white>" + NightmaticaSRV.esc(plugin.pastes.cache.describe()) + "</white>\n"
                + " <gray>Uploads <white>" + plugin.uploads.totalFiles + "</white> (" + NightmaticaSRV.bytes(plugin.uploads.totalReceived) + "), active " + plugin.uploads.activeCount()
                + "\n <gray>Players with Nightmatica: <white>" + plugin.net.moddedCount());
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String label, String[] a) {
        if (a.length == 1) return SUBS.stream().filter(x -> x.startsWith(a[0].toLowerCase(Locale.ROOT))).toList();
        String sub = a[0].toLowerCase(Locale.ROOT);
        if (a.length == 2 && List.of("info", "load", "paste", "preview", "convert").contains(sub)) {
            Player p = s instanceof Player pl ? pl : null;
            boolean admin = s.hasPermission("nightmatica.admin");
            Path base = admin || p == null ? NightmaticaSRV.schematicsDir() : NightmaticaSRV.playerDir(p.getUniqueId());
            String pre = a[1].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (Path x : schematics(p, admin)) {
                String r = base.relativize(x).toString().replace('\\', '/');
                if (r.toLowerCase(Locale.ROOT).contains(pre)) out.add(r);
                if (out.size() >= 50) break;
            }
            return out;
        }
        if (a.length == 3 && sub.equals("convert")) return List.of("schem", "nightmatic", "litematic");
        if (a.length >= 3 && sub.equals("paste")) return List.of("-a", "-e", "-b", "-o", "-r", "-mx", "-mz");
        if (a.length == 2 && sub.equals("optimize")) return List.of("on", "off");
        return List.of();
    }
}
