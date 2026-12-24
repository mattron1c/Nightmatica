package dev.nightmatica.srv.opt;

import dev.nightmatica.srv.NightmaticaSRV;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server optimizations that use only the public Bukkit/Paper API - no packet listeners, no Netty
 * handlers, no reflection - so ProtocolLib, ViaVersion and anticheats are unaffected:
 * <ul>
 *   <li>dynamic chunk SEND distance under load (simulation distance - mobs, redstone, PvP - untouched);</li>
 *   <li>join ramp: a joining player's nearby chunks arrive first;</li>
 *   <li>AFK players get the minimum send distance;</li>
 *   <li>asynchronous chunk preloading ahead of fast travel (elytra, horses, boats, minecarts).</li>
 * </ul>
 * Players in PvP combat are never touched.
 */
public final class Optimizer implements Listener {
    private final NightmaticaSRV plugin;
    private BukkitTask task, preloadTask;
    private final Map<UUID, Long> combat = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastMove = new ConcurrentHashMap<>();
    private final Map<UUID, Location> lastPos = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> rampTarget = new ConcurrentHashMap<>();
    private final Set<UUID> changed = ConcurrentHashMap.newKeySet();
    private final ArrayDeque<long[]> preloadQueue = new ArrayDeque<>();
    private final Set<Long> preloadSeen = new HashSet<>();
    private int penalty; // how many steps the send distance is currently lowered
    public volatile long preloaded, adjustments;
    private volatile boolean enabled;

    public Optimizer(NightmaticaSRV plugin) { this.plugin = plugin; }

    public boolean enabled() { return enabled; }
    public int penalty() { return penalty; }

    public void start() {
        stop();
        enabled = plugin.conf.optEnabled;
        if (!enabled) return;
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 100L, 100L);
        if (plugin.conf.preload) preloadTask = Bukkit.getScheduler().runTaskTimer(plugin, this::preloadTick, 20L, 5L);
    }

    public void stop() {
        if (task != null) task.cancel();
        if (preloadTask != null) preloadTask.cancel();
        task = preloadTask = null;
        // give every player their normal send distance back
        for (UUID u : changed) {
            Player p = Bukkit.getPlayer(u);
            if (p != null) try { p.setSendViewDistance(-1); } catch (Throwable ignored) {}
        }
        changed.clear();
        rampTarget.clear();
        penalty = 0;
        enabled = false;
    }

    private boolean inCombat(Player p) {
        Long t = combat.get(p.getUniqueId());
        return t != null && System.currentTimeMillis() - t < plugin.conf.combatSeconds * 1000L;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        Entity d = e.getDamager();
        if (d instanceof Projectile pr && pr.getShooter() instanceof Entity s) d = s;
        if (e.getEntity() instanceof Player v && d instanceof Player a) {
            long now = System.currentTimeMillis();
            combat.put(v.getUniqueId(), now);
            combat.put(a.getUniqueId(), now);
            // restore immediately: a fighter always sees the full area
            restore(v);
            restore(a);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        lastMove.put(p.getUniqueId(), System.currentTimeMillis());
        if (!enabled || !plugin.conf.joinRamp) return;
        int full = p.getWorld().getViewDistance();
        int start = Math.min(full, Math.max(plugin.conf.minSend, 4));
        if (start >= full) return;
        try {
            p.setSendViewDistance(start);
            changed.add(p.getUniqueId());
            rampTarget.put(p.getUniqueId(), full);
        } catch (Throwable ignored) {}
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        combat.remove(u);
        lastMove.remove(u);
        lastPos.remove(u);
        rampTarget.remove(u);
        changed.remove(u);
    }

    private void restore(Player p) {
        if (changed.remove(p.getUniqueId())) {
            try { p.setSendViewDistance(-1); } catch (Throwable ignored) {}
        }
        rampTarget.remove(p.getUniqueId());
    }

    /** Every 5 s on the main thread. */
    private void tick() {
        var c = plugin.conf;
        double mspt = Bukkit.getAverageTickTime();
        if (c.dynamicSend) {
            if (mspt > c.highMspt && penalty < 8) penalty++;
            else if (mspt < c.lowMspt && penalty > 0) penalty--;
        } else penalty = 0;
        long now = System.currentTimeMillis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID u = p.getUniqueId();
            Location loc = p.getLocation();
            Location prev = lastPos.put(u, loc);
            if (prev == null || prev.getWorld() != loc.getWorld() || prev.distanceSquared(loc) > 0.25
                    || Math.abs(prev.getYaw() - loc.getYaw()) > 2) lastMove.put(u, now);
            if (inCombat(p)) { restore(p); continue; }
            int full = p.getWorld().getViewDistance();
            int target = full;
            Integer ramp = rampTarget.get(u);
            if (ramp != null) {
                int cur = p.getSendViewDistance();
                if (cur < 0) cur = full;
                target = Math.min(full, cur + 2);
                if (target >= ramp) rampTarget.remove(u);
            }
            if (penalty > 0) target = Math.min(target, full - penalty);
            boolean afk = c.afkMinutes > 0 && now - lastMove.getOrDefault(u, now) > c.afkMinutes * 60_000L;
            if (afk) target = Math.min(target, c.minSend);
            target = Math.max(Math.min(c.minSend, full), target);
            try {
                if (target >= full) {
                    if (changed.remove(u)) { p.setSendViewDistance(-1); adjustments++; }
                } else if (p.getSendViewDistance() != target) {
                    p.setSendViewDistance(target);
                    changed.add(u);
                    adjustments++;
                }
            } catch (Throwable ignored) {}
        }
        if (preloadSeen.size() > 20_000) preloadSeen.clear();
        combat.entrySet().removeIf(en -> now - en.getValue() > 600_000L);
    }

    /** Every 5 ticks: queue chunks ahead of fast-moving players and load a few of them asynchronously. */
    private void preloadTick() {
        var c = plugin.conf;
        if (Bukkit.getAverageTickTime() > c.highMspt) return; // never add work while lagging
        for (Player p : Bukkit.getOnlinePlayers()) {
            Vector v = p.isInsideVehicle() && p.getVehicle() != null ? p.getVehicle().getVelocity() : p.getVelocity();
            double speed = Math.hypot(v.getX(), v.getZ());
            if (speed < 0.5 && !p.isGliding()) continue; // ~10 blocks/s
            if (p.isGliding()) speed = Math.max(speed, 1.0);
            Location l = p.getLocation();
            Vector dir = speed > 0.05 ? new Vector(v.getX(), 0, v.getZ()).normalize() : l.getDirection().setY(0).normalize();
            double dist = speed * 20 * c.preloadSeconds;
            int view = Math.min(p.getWorld().getViewDistance(), 10);
            double px = l.getX() + dir.getX() * dist, pz = l.getZ() + dir.getZ() * dist;
            int cx = (int) Math.floor(px) >> 4, cz = (int) Math.floor(pz) >> 4;
            int r = Math.max(1, view / 3);
            for (int dx = -r; dx <= r; dx++)
                for (int dz = -r; dz <= r; dz++) {
                    long key = (((long) (cx + dx)) << 32) ^ ((cz + dz) & 0xFFFFFFFFL) ^ ((long) p.getWorld().getUID().hashCode() << 52);
                    if (preloadSeen.add(key) && preloadQueue.size() < 512)
                        preloadQueue.add(new long[]{cx + dx, cz + dz, p.getWorld().getUID().getMostSignificantBits(), p.getWorld().getUID().getLeastSignificantBits()});
                }
        }
        for (int i = 0; i < c.preloadPerTick && !preloadQueue.isEmpty(); i++) {
            long[] q = preloadQueue.poll();
            World w = Bukkit.getWorld(new UUID(q[2], q[3]));
            if (w == null) continue;
            int x = (int) q[0], z = (int) q[1];
            if (w.isChunkLoaded(x, z)) continue;
            if (w.getWorldBorder().isInside(new Location(w, x * 16 + 8, 64, z * 16 + 8))) {
                w.getChunkAtAsync(x, z, true).thenRun(() -> preloaded++);
            }
        }
    }
}
