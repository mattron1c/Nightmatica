package dev.nightmatica.capture;

import dev.nightmatica.Nightmatica;
import dev.nightmatica.util.Cmd;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;

import java.util.function.LongPredicate;

/**
 * Moves the player (with /tp, needs OP) towards chunks that still have to be loaded, so a huge area can
 * be saved or pasted on a server without flying around by hand. Waits until the target chunk arrives.
 */
public final class AutoTour {
    private final Vec3 start;
    private final double y;
    private long target = Long.MIN_VALUE;
    private int waited;
    private int hops;
    private boolean warned;

    public AutoTour() {
        var p = Minecraft.getInstance().player;
        this.start = p == null ? Vec3.ZERO : p.position();
        this.y = p == null ? 100 : p.getY();
    }

    public int hops() { return hops; }

    /**
     * @param pending chunk keys (ChunkPos.asLong) still to visit
     * @param loaded tells whether a chunk is loaded on the client
     * @return a short status line
     */
    public String step(long[] pending, int pendingCount, LongPredicate loaded) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return "";
        if (!Cmd.isOp()) {
            if (!warned) { warned = true; Nightmatica.warn("Auto-Tour needs OP (it uses /tp). Fly to the area yourself, or ask for OP."); }
            return "Auto-Tour needs OP";
        }
        if (target != Long.MIN_VALUE && !loaded.test(target) && waited++ < 120) return "Waiting for chunks near the tour stop";
        // Pick the nearest chunk that is not loaded.
        double px = mc.player.getX(), pz = mc.player.getZ();
        long best = Long.MIN_VALUE;
        double bestD = Double.MAX_VALUE;
        for (int i = 0; i < pendingCount; i++) {
            long k = pending[i];
            if (loaded.test(k)) return "Capturing";
            int cx = (int) k, cz = (int) (k >> 32);
            double dx = cx * 16 + 8 - px, dz = cz * 16 + 8 - pz;
            double d = dx * dx + dz * dz;
            if (d < bestD) { bestD = d; best = k; }
        }
        if (best == Long.MIN_VALUE) return "";
        target = best;
        waited = 0;
        hops++;
        int cx = (int) best, cz = (int) (best >> 32);
        Cmd.send(String.format(java.util.Locale.ROOT, "tp @s %d %.1f %d", cx * 16 + 8, y, cz * 16 + 8));
        return "Teleporting to chunk " + cx + ", " + cz;
    }

    public void finish(boolean returnToStart) {
        if (returnToStart && hops > 0 && Cmd.isOp())
            Cmd.send(String.format(java.util.Locale.ROOT, "tp @s %.2f %.2f %.2f", start.x, start.y, start.z));
    }
}
