package dev.nightmatica.srv.paste;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.EditSessionBuilder;
import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.function.operation.Operation;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.math.Vector3;
import com.sk89q.worldedit.math.transform.AffineTransform;
import com.sk89q.worldedit.session.ClipboardHolder;
import dev.nightmatica.srv.NightmaticaSRV;
import dev.nightmatica.srv.format.NightFormats;
import dev.nightmatica.srv.net.Proto;
import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Loads and pastes schematics through FAWE's EditSession API on worker threads. Nothing is sent as a
 * chat command, so huge pastes never hit "too many commands" kicks or Minehut's command overflow,
 * and every paste is remembered in the player's WorldEdit history so //undo works as usual.
 */
public final class PasteService {
    public interface Done { void done(boolean ok, String message); }

    private final NightmaticaSRV plugin;
    private final ExecutorService workers;
    /** One thread that decodes the next schematic while the current one is still pasting. */
    private final ExecutorService loader;
    public final ClipboardCache cache = new ClipboardCache();
    private final AtomicInteger queued = new AtomicInteger(), running = new AtomicInteger();
    public final AtomicLong totalBlocks = new AtomicLong(), totalPastes = new AtomicLong();

    public PasteService(NightmaticaSRV plugin) {
        this.plugin = plugin;
        AtomicInteger n = new AtomicInteger();
        workers = Executors.newFixedThreadPool(plugin.conf.pasteConcurrent, r -> {
            Thread t = new Thread(r, "NightmaticaSRV-Paste-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        loader = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "NightmaticaSRV-Load");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });
        configure();
    }

    /** Re-reads the cache limits (on enable and /fn reload). */
    public void configure() {
        var c = plugin.conf;
        cache.configure(c.cacheMaxBlocks, c.cacheMaxEntryBlocks, c.cacheMaxEntries, c.cacheMinutes * 60_000L);
    }

    public void shutdown() {
        workers.shutdownNow();
        loader.shutdownNow();
        cache.clear();
    }
    public int queued() { return queued.get(); }
    public int running() { return running.get(); }

    /** Waits (max 5 s) while the server is lagging, so a paste does not start in the middle of a lag spike. */
    private volatile long lastPasteEnd;

    private long waitForTps() {
        // Right after a paste the average still contains that paste's own work: don't wait on ourselves.
        long from = System.currentTimeMillis(), until = from + 5_000;
        if (from - lastPasteEnd < 15_000) return 0;
        while (Bukkit.getAverageTickTime() > plugin.conf.waitMspt && System.currentTimeMillis() < until) {
            try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        return System.currentTimeMillis() - from;
    }

    private void submit(Runnable r) {
        queued.incrementAndGet();
        workers.execute(() -> {
            queued.decrementAndGet();
            running.incrementAndGet();
            try {
                r.run();
            } finally {
                running.decrementAndGet();
            }
        });
    }

    public static Clipboard load(File f) throws Exception {
        return NightFormats.load(f);
    }

    public void loadToClipboard(Player p, File file, Done done, Consumer<Float> progress) {
        submit(() -> {
            long t0 = System.currentTimeMillis();
            try {
                Clipboard cb = load(file);
                var actor = BukkitAdapter.adapt(p);
                LocalSession s = WorldEdit.getInstance().getSessionManager().get(actor);
                s.setClipboard(new ClipboardHolder(cb));
                BlockVector3 d = cb.getDimensions();
                String m = "Loaded " + file.getName() + " (" + d.x() + "x" + d.y() + "x" + d.z() + ") into your clipboard in "
                        + (System.currentTimeMillis() - t0) + " ms - use //paste";
                NightmaticaSRV.msg(p, "<green>" + NightmaticaSRV.esc(m));
                done.done(true, m);
            } catch (Throwable e) {
                plugin.getLogger().warning("Load of " + file + " failed: " + e);
                done.done(false, "Load failed: " + e.getMessage());
            }
        });
    }

    /** Clockwise quarter turns + mirror (applied first) as a WorldEdit transform. */
    public static AffineTransform transform(int rot, int mirror) {
        AffineTransform t = new AffineTransform();
        if (rot != 0) t = t.rotateY(-90.0 * rot);
        if (mirror == 1) t = t.scale(-1, 1, 1);
        else if (mirror == 2) t = t.scale(1, 1, -1);
        return t;
    }

    /** Paste position so that the transformed box's minimum corner lands on (x, y, z). */
    public static BlockVector3 pasteTo(Clipboard cb, AffineTransform t, int x, int y, int z) {
        BlockVector3 o = cb.getOrigin(), a = cb.getRegion().getMinimumPoint().subtract(o), b = cb.getRegion().getMaximumPoint().subtract(o);
        double mx = Double.MAX_VALUE, my = Double.MAX_VALUE, mz = Double.MAX_VALUE;
        for (int i = 0; i < 8; i++) {
            Vector3 c = Vector3.at((i & 1) == 0 ? a.x() : b.x(), (i & 2) == 0 ? a.y() : b.y(), (i & 4) == 0 ? a.z() : b.z());
            Vector3 v = t.apply(c);
            mx = Math.min(mx, v.x()); my = Math.min(my, v.y()); mz = Math.min(mz, v.z());
        }
        return BlockVector3.at(x - Math.round(mx), y - Math.round(my), z - Math.round(mz));
    }

    public void paste(Player p, File file, Proto.PasteParams pp, Done done, Consumer<Float> progress) {
        String name = file.getName();
        int ahead = queued.get() + running.get();
        if (ahead >= plugin.conf.pasteConcurrent) NightmaticaSRV.msg(p, "<gray>Paste queued (" + ahead + " ahead)…");
        Future<ClipboardCache.Lease> loading = loader.submit(() -> cache.borrow(file, PasteService::load));
        submit(() -> {
            long t0 = System.currentTimeMillis();
            ClipboardCache.Lease lease = null;
            BossBar bar = plugin.conf.bossbar ? BossBar.bossBar(NightmaticaSRV.mm("<#c9b6ff>Loading " + NightmaticaSRV.esc(name)), 0f, BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS) : null;
            if (bar != null) p.showBossBar(bar);
            BukkitTask ticker = null;
            try {
                try {
                    lease = loading.get();
                } catch (ExecutionException e) {
                    throw e.getCause() == null ? e : e.getCause();
                }
                Clipboard cb = lease.clipboard();
                long loadMs = System.currentTimeMillis() - t0;
                long waited = waitForTps();
                World bw = pp.world().isEmpty() ? null : Bukkit.getWorld(NamespacedKey.fromString(pp.world()) == null ? NamespacedKey.minecraft("overworld") : NamespacedKey.fromString(pp.world()));
                if (bw == null) bw = p.getWorld();
                var actor = BukkitAdapter.adapt(p);
                LocalSession session = WorldEdit.getInstance().getSessionManager().get(actor);
                EditSessionBuilder builder = WorldEdit.getInstance().newEditSessionBuilder().world(BukkitAdapter.adapt(bw)).actor(actor);
                if (plugin.conf.adminUnlimited && p.hasPermission("nightmatica.admin")) builder = builder.limitUnlimited();
                if (plugin.conf.relight != null) builder = builder.relightMode(plugin.conf.relight);
                long volume = cb.getRegion().getVolume();
                EditSession es = builder.build();
                long changed;
                try {
                    AffineTransform t = pp.atOrigin() ? new AffineTransform() : transform(pp.rot(), pp.mirror());
                    BlockVector3 to = pp.atOrigin() ? cb.getOrigin() : pasteTo(cb, t, pp.x(), pp.y(), pp.z());
                    // biomes only travel through FAWE's own copy
                    FastPaste fast = plugin.conf.fastPaste && FastPaste.supports(cb) && FastPaste.queueOf(es) != null && !(pp.biomes() && cb.hasBiomes())
                            ? new FastPaste(cb, t, to, pp.air()) : null;
                    if (bar != null) bar.name(NightmaticaSRV.mm("<#c9b6ff>Pasting " + NightmaticaSRV.esc(name)));
                    // also without a boss bar: the mod takes two silent minutes for a dead server
                    ticker = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, () -> {
                        float f = volume <= 0 ? 0f : Math.min(1f, (fast != null ? fast.visited.sum() : es.getBlockChangeCount()) / (float) volume);
                        if (bar != null) bar.progress(Math.max(0.02f, f));
                        progress.accept(f);
                    }, 10L, 10L);
                    if (fast != null) {
                        fast.run(es, pp.entities());
                        changed = fast.placed.sum();
                    } else {
                        ClipboardHolder holder = new ClipboardHolder(cb);
                        holder.setTransform(t);
                        Operation op = holder.createPaste(es).to(to).ignoreAirBlocks(!pp.air())
                                .copyEntities(pp.entities()).copyBiomes(pp.biomes()).build();
                        Operations.complete(op);
                        changed = es.getBlockChangeCount();
                    }
                } finally {
                    es.close(); // flushes FAWE's queue
                    // so //undo and /fn undo revert it, also when it stopped halfway. The short remember(es) skips
                    // edits whose own block counter is 0, which a chunk-wise paste on a single queue never raises
                    session.remember(es, true, actor.getLimit().MAX_HISTORY);
                }
                if (ticker != null) ticker.cancel();
                long ms = System.currentTimeMillis() - t0;
                totalBlocks.addAndGet(changed);
                totalPastes.incrementAndGet();
                String m = "Pasted " + name + " (" + String.format("%,d", changed) + " blocks) in " + String.format("%.1f", ms / 1000.0)
                        + " s (" + (lease.hit ? "from cache" : "load " + loadMs + " ms") + (waited > 400 ? ", " + String.format("%.1f", waited / 1000.0) + " s waiting for lag" : "") + "). //undo or /fn undo to revert.";
                NightmaticaSRV.msg(p, "<green>" + NightmaticaSRV.esc(m));
                done.done(true, m);
            } catch (Throwable e) {
                if (ticker != null) ticker.cancel();
                plugin.getLogger().warning("Paste of " + file + " for " + p.getName() + " failed: " + e);
                NightmaticaSRV.msg(p, "<red>Paste failed: " + NightmaticaSRV.esc(String.valueOf(e.getMessage())));
                done.done(false, "Paste failed: " + e.getMessage());
            } finally {
                lastPasteEnd = System.currentTimeMillis();
                if (lease != null) lease.release();
                if (bar != null) p.hideBossBar(bar);
                cache.sweep();
            }
        });
    }

    public void undo(Player p, Done done) {
        submit(() -> {
            try {
                var actor = BukkitAdapter.adapt(p);
                LocalSession s = WorldEdit.getInstance().getSessionManager().get(actor);
                EditSession undone = s.undo(null, actor);
                if (undone == null) {
                    done.done(false, "Nothing left to undo");
                    NightmaticaSRV.msg(p, "<gray>Nothing left to undo.");
                    return;
                }
                undone.close();
                done.done(true, "Undone");
                NightmaticaSRV.msg(p, "<green>Undone.");
            } catch (Throwable e) {
                done.done(false, "Undo failed: " + e.getMessage());
            }
        });
    }
}
