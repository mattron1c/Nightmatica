package dev.nightmatica.srv.net;

import dev.nightmatica.srv.NightmaticaSRV;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import java.util.zip.CRC32;

/**
 * Receives schematics streamed from the mod in small chunks, writes them off the main thread, checks
 * size and CRC32, and files them into FAWE's schematics folder (under uploads/). Identical files are
 * recognised by size + CRC, so pasting the same schematic twice uploads it only once.
 */
public final class Uploads {
    private final NightmaticaSRV plugin;
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "NightmaticaSRV-Upload");
        t.setDaemon(true);
        return t;
    });
    private final Map<UUID, Map<Long, Upload>> active = new ConcurrentHashMap<>();
    private final File indexFile;
    private final YamlConfiguration index;
    public volatile long totalReceived, totalFiles;

    private static final class Upload {
        long id, size, crc, received, started = System.currentTimeMillis();
        String name;
        int action, nextSeq;
        Proto.PasteParams params;
        Path tmp;
        OutputStream out;
        final CRC32 crc32 = new CRC32();
        volatile boolean failed;
    }

    public Uploads(NightmaticaSRV plugin) {
        this.plugin = plugin;
        indexFile = new File(plugin.getDataFolder(), "upload-index.yml");
        index = YamlConfiguration.loadConfiguration(indexFile);
    }

    public void shutdown() {
        for (UUID u : new ArrayList<>(active.keySet())) cancelAll(u);
        io.shutdown();
    }

    private Path uploadDir(UUID player) {
        return NightmaticaSRV.playerDir(player).resolve(plugin.conf.uploadFolder);
    }

    static String sanitize(String name) {
        String n = name.replace('\\', '/');
        n = n.substring(n.lastIndexOf('/') + 1);
        n = n.replaceAll("[^A-Za-z0-9._\\- ()\\[\\]+]", "_").trim();
        while (n.startsWith(".")) n = n.substring(1);
        if (n.isEmpty()) n = "upload.schem";
        if (n.length() > 96) {
            int dot = n.lastIndexOf('.');
            String ext = dot > 0 ? n.substring(dot) : "";
            n = n.substring(0, 96 - ext.length()) + ext;
        }
        String low = n.toLowerCase(Locale.ROOT);
        if (!(low.endsWith(".nightmatic") || low.endsWith(".schem") || low.endsWith(".litematic") || low.endsWith(".schematic")))
            n = n + ".schem";
        return n;
    }

    private static String key(UUID player, long size, long crc) {
        return player + "." + size + "-" + Long.toHexString(crc);
    }

    /** Name (relative to the player's schematics folder) of an identical file uploaded before, or null. */
    public synchronized String find(Player p, String name, long size, long crc) {
        if (!p.hasPermission("nightmatica.upload")) return null;
        String rel = index.getString(key(p.getUniqueId(), size, crc));
        if (rel == null) return null;
        File f = NightmaticaSRV.playerDir(p.getUniqueId()).resolve(rel).toFile();
        if (!f.isFile()) { // (size may differ: .schem uploads get their entities repaired after arriving)
            index.set(key(p.getUniqueId(), size, crc), null);
            return null;
        }
        return rel;
    }

    private synchronized void remember(UUID player, long size, long crc, String rel) {
        index.set(key(player, size, crc), rel);
        try {
            index.save(indexFile);
        } catch (IOException ignored) {}
    }

    public void begin(Player p, long id, String name, long size, long crc, int action, Proto.PasteParams params) {
        UUID u = p.getUniqueId();
        NetHandler net = plugin.net;
        if (!p.hasPermission("nightmatica.upload")) { net.done(p, id, false, "You don't have permission to upload (nightmatica.upload)"); return; }
        if (action == Proto.ACT_PASTE && !p.hasPermission("nightmatica.paste")) { net.done(p, id, false, "You don't have permission to paste (nightmatica.paste)"); return; }
        if (size <= 0 || size > plugin.conf.maxUpload) {
            net.done(p, id, false, "File is " + NightmaticaSRV.bytes(size) + "; this server accepts up to " + NightmaticaSRV.bytes(plugin.conf.maxUpload));
            return;
        }
        Map<Long, Upload> mine = active.computeIfAbsent(u, k -> new ConcurrentHashMap<>());
        if (mine.size() >= plugin.conf.uploadsPerPlayer) { net.done(p, id, false, "Another upload is still running"); return; }
        Upload up = new Upload();
        up.id = id; up.size = size; up.crc = crc; up.action = action; up.params = params;
        up.name = sanitize(name);
        mine.put(id, up);
        io.execute(() -> {
            try {
                Files.createDirectories(plugin.getDataFolder().toPath().resolve("tmp"));
                up.tmp = Files.createTempFile(plugin.getDataFolder().toPath().resolve("tmp"), "up-", ".part");
                up.out = new BufferedOutputStream(Files.newOutputStream(up.tmp), 1 << 20);
            } catch (IOException e) {
                fail(u, up, "Could not create upload file: " + e.getMessage());
                return;
            }
            net.ack(p, id, -1); // ready
        });
    }

    public void chunk(Player p, long id, int seq, byte[] data) {
        UUID u = p.getUniqueId();
        Upload up = get(u, id);
        if (up == null || up.failed) return;
        io.execute(() -> {
            if (up.failed || up.out == null) return;
            if (seq != up.nextSeq) { fail(u, up, "Upload out of order (chunk " + seq + ", expected " + up.nextSeq + ")"); return; }
            if (up.received + data.length > up.size) { fail(u, up, "Upload is larger than announced"); return; }
            try {
                up.out.write(data);
            } catch (IOException e) {
                fail(u, up, "Disk write failed: " + e.getMessage());
                return;
            }
            up.crc32.update(data);
            up.received += data.length;
            totalReceived += data.length;
            up.nextSeq++;
            if (up.nextSeq % Proto.ACK_EVERY == 0) {
                plugin.net.ack(p, id, seq);
                plugin.net.progress(p, id, (float) up.received / up.size, "Uploading " + NightmaticaSRV.bytes(up.received) + " / " + NightmaticaSRV.bytes(up.size));
            }
        });
    }

    public void end(Player p, long id) {
        UUID u = p.getUniqueId();
        Upload up = get(u, id);
        if (up == null) return;
        io.execute(() -> {
            if (up.failed) return;
            try {
                up.out.close();
            } catch (IOException e) {
                fail(u, up, "Disk write failed: " + e.getMessage());
                return;
            }
            if (up.received != up.size) { fail(u, up, "Upload incomplete (" + up.received + " of " + up.size + " bytes)"); return; }
            if (up.crc32.getValue() != up.crc) { fail(u, up, "Upload corrupted (checksum mismatch) - try again"); return; }
            Path dir = uploadDir(u);
            Path target;
            try {
                Files.createDirectories(dir);
                target = unique(dir, up.name);
                Files.move(up.tmp, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                fail(u, up, "Could not store the upload: " + e.getMessage());
                return;
            }
            if (target.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".schem")) {
                // so a plain //schem load works too, not only NightmaticaSRV's own loader
                try {
                    var fix = dev.nightmatica.srv.format.NightFormats.repairFile(target.toFile(), null);
                    if (fix != null) plugin.getLogger().info("Repaired " + fix.clamped() + " / dropped " + fix.dropped()
                            + " entities in upload " + target.getFileName() + " so FAWE can load it");
                } catch (Exception e) {
                    plugin.getLogger().warning("Could not check entities of " + target + ": " + e);
                }
            }
            remove(u, id);
            totalFiles++;
            String rel = NightmaticaSRV.playerDir(u).relativize(target).toString().replace('\\', '/');
            remember(u, up.size, up.crc, rel);
            long ms = System.currentTimeMillis() - up.started;
            plugin.getLogger().info(p.getName() + " uploaded " + rel + " (" + NightmaticaSRV.bytes(up.size) + ", " + ms + " ms)");
            after(p, id, target.toFile(), rel, up.action, up.params);
        });
    }

    /** Stored file + action (shared by fresh uploads and PASTE_STORED). */
    private void after(Player p, long id, File file, String rel, int action, Proto.PasteParams params) {
        NetHandler net = plugin.net;
        switch (action) {
            case Proto.ACT_LOAD -> plugin.pastes.loadToClipboard(p, file, (ok, msg) -> net.done(p, id, ok, msg), f -> net.progress(p, id, f, "Loading"));
            case Proto.ACT_PASTE -> plugin.pastes.paste(p, file, params, (ok, msg) -> net.done(p, id, ok, msg), f -> net.progress(p, id, f, "Pasting"));
            default -> {
                net.done(p, id, true, "Stored as " + rel + "  (//schem load " + rel + ")");
                NightmaticaSRV.msg(p, "<gray>Upload stored as <white>" + NightmaticaSRV.esc(rel) + "</white>. "
                        + "<click:suggest_command:'/fn paste " + NightmaticaSRV.esc(rel) + "'><aqua>[paste]</aqua></click> "
                        + "<click:suggest_command:'/fn load " + NightmaticaSRV.esc(rel) + "'><aqua>[load]</aqua></click>");
            }
        }
    }

    public void useStored(Player p, long id, String serverName, int action, Proto.PasteParams params) {
        boolean admin = p.hasPermission("nightmatica.admin");
        if (!p.hasPermission(action == Proto.ACT_PASTE ? "nightmatica.paste" : "nightmatica.upload")) {
            plugin.net.done(p, id, false, "No permission");
            return;
        }
        File f = NightmaticaSRV.resolve(p.getUniqueId(), serverName, admin);
        if (f == null || !f.isFile()) { plugin.net.done(p, id, false, "Not found on the server: " + serverName); return; }
        after(p, id, f, serverName, action, params);
    }

    private static Path unique(Path dir, String name) throws IOException {
        Path p = dir.resolve(name);
        if (!Files.exists(p)) return p;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i < 10_000; i++) {
            Path q = dir.resolve(base + "-" + i + ext);
            if (!Files.exists(q)) return q;
        }
        throw new IOException("Too many files named " + name);
    }

    public void cancel(UUID u, long id, String why) {
        Upload up = get(u, id);
        if (up != null) io.execute(() -> fail(u, up, why));
    }

    public void cancelAll(UUID u) {
        Map<Long, Upload> m = active.get(u);
        if (m == null) return;
        for (Upload up : new ArrayList<>(m.values())) io.execute(() -> fail(u, up, null));
    }

    public int activeCount() {
        int n = 0;
        for (Map<Long, Upload> m : active.values()) n += m.size();
        return n;
    }

    private Upload get(UUID u, long id) {
        Map<Long, Upload> m = active.get(u);
        return m == null ? null : m.get(id);
    }

    private void remove(UUID u, long id) {
        Map<Long, Upload> m = active.get(u);
        if (m != null) {
            m.remove(id);
            if (m.isEmpty()) active.remove(u);
        }
    }

    /** Runs on the io thread. */
    private void fail(UUID u, Upload up, String why) {
        if (up.failed) return;
        up.failed = true;
        remove(u, up.id);
        try { if (up.out != null) up.out.close(); } catch (IOException ignored) {}
        try { if (up.tmp != null) Files.deleteIfExists(up.tmp); } catch (IOException ignored) {}
        Player p = plugin.getServer().getPlayer(u);
        if (p != null && why != null) plugin.net.done(p, up.id, false, why);
    }

    /** Deletes uploads older than uploads.expire-days and stale temp files. */
    public void expire() {
        long now = System.currentTimeMillis();
        Path tmp = plugin.getDataFolder().toPath().resolve("tmp");
        if (Files.isDirectory(tmp)) {
            try (Stream<Path> s = Files.list(tmp)) {
                s.filter(p -> now - p.toFile().lastModified() > 6 * 3600_000L).forEach(p -> p.toFile().delete());
            } catch (IOException ignored) {}
        }
        int days = plugin.conf.expireDays;
        if (days > 0) purge(days);
    }

    /** @return number of uploads deleted */
    public int purge(int days) {
        long cutoff = System.currentTimeMillis() - days * 86_400_000L;
        int[] n = {0};
        Path base = NightmaticaSRV.schematicsDir();
        String folder = plugin.conf.uploadFolder;
        try (Stream<Path> s = Files.walk(base, 3)) {
            s.filter(Files::isRegularFile)
                    .filter(p -> p.getParent() != null && p.getParent().getFileName().toString().equals(folder))
                    .filter(p -> p.toFile().lastModified() < cutoff)
                    .forEach(p -> { if (p.toFile().delete()) n[0]++; });
        } catch (IOException ignored) {}
        return n[0];
    }

    /** Uploads of one player, newest first. */
    public List<File> list(UUID player) {
        File[] fs = uploadDir(player).toFile().listFiles(File::isFile);
        List<File> l = fs == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(fs));
        l.sort(Comparator.comparingLong(File::lastModified).reversed());
        return l;
    }
}
