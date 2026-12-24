package dev.nightmatica.render;

import dev.nightmatica.Actions;
import dev.nightmatica.NmConfig;
import dev.nightmatica.gui.Model3D;
import dev.nightmatica.job.JobManager;
import dev.nightmatica.paste.PasteJob;
import dev.nightmatica.paste.Placement;
import dev.nightmatica.schematic.Clip;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Shows the loaded schematic in the world before it is pasted: every block around the player that is still
 * missing appears as a see-through block in its own colour, blocks of the wrong kind turn red. The area is
 * compared a little per tick, so it costs next to nothing.
 */
public final class Ghost {
    private Ghost() {}

    private static final int MAX = 3500;
    private static final long BUDGET = 1_500_000L;

    /** The finished picture. */
    static LongArrayList at = new LongArrayList();
    static IntArrayList color = new IntArrayList();
    private static LongArrayList nextAt = new LongArrayList();
    private static IntArrayList nextColor = new IntArrayList();
    private static int missing, wrong, nextMissing, nextWrong;

    private static Placement of;
    private static BlockState[] states;
    private static int[] colors;
    private static int step = -1, pause;
    private static BlockPos centre = BlockPos.ZERO;
    /** Layer shown, counted from the bottom of the schematic. */
    public static int layer;

    public static void clear() {
        at = new LongArrayList(); color = new IntArrayList();
        missing = wrong = 0;
        step = -1;
        pause = 0;
        of = null;
    }

    public static void moveLayer(int by) {
        Placement p = Actions.placement;
        if (p == null) return;
        NmConfig c = NmConfig.get();
        if (c.layerMode == 0) { c.layerMode = 1; NmConfig.save(); }
        else layer += by;
        layer = Math.max(0, Math.min(p.sizeY() - 1, layer));
        restart();
    }

    /** Something changed: look again right away. */
    public static void restart() { step = -1; pause = 0; }

    public static String status() {
        Placement p = Actions.placement;
        NmConfig c = NmConfig.get();
        if (p == null || !c.ghost) return null;
        String s = "\u25c9 " + (c.layerMode == 0 ? "All layers" : (c.layerMode == 1 ? "Layer " : "Up to layer ") + (layer + 1) + "/" + p.sizeY());
        if (missing + wrong == 0) return s + " \u00b7 nothing to place nearby";
        return s + " \u00b7 " + missing + (nextFull ? "+" : "") + " to place" + (wrong > 0 ? " \u00b7 " + wrong + " wrong" : "");
    }

    private static boolean nextFull;

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        Placement p = Actions.placement;
        NmConfig c = NmConfig.get();
        if (p == null || !c.ghost || mc.level == null || mc.player == null || JobManager.busy(PasteJob.class)) {
            if (of != null || !at.isEmpty()) clear();
            return;
        }
        if (of != p) { clear(); of = p; layer = Math.max(0, Math.min(p.sizeY() - 1, layer)); }
        int r = c.ghostRange;
        if (step < 0) {
            if (pause-- > 0) return;
            centre = mc.player.blockPosition();
            states = p.transformedPalette();
            colors = new int[states.length];
            for (int i = 0; i < states.length; i++) colors[i] = states[i].isAir() ? 0 : Model3D.colorOf(states[i]) == 0 ? 0xFFD8D8D8 : Model3D.colorOf(states[i]);
            nextAt = new LongArrayList(); nextColor = new IntArrayList();
            nextMissing = nextWrong = 0;
            step = 0;
        }
        long end = System.nanoTime() + BUDGET;
        // rows of blocks, from the player's height outwards, so the nearest ones win when there are too many
        while (step <= r * 2) {
            int dy = (step & 1) == 0 ? step / 2 : -(step + 1) / 2;
            plane(p, mc.level, centre.getY() + dy, r, c);
            step++;
            if (System.nanoTime() > end) break;
        }
        if (step > r * 2) {
            at = nextAt; color = nextColor; missing = nextMissing; wrong = nextWrong;
            nextFull = at.size() >= MAX;
            step = -1;
            pause = 4;
        }
    }

    private static void plane(Placement p, Level level, int y, int r, NmConfig cfg) {
        Clip clip = p.clip;
        BlockPos o = p.origin;
        int ly = y - o.getY();
        if (ly < 0 || ly >= clip.sizeY || nextAt.size() >= MAX) return;
        if (cfg.layerMode == 1 && ly != layer || cfg.layerMode == 2 && ly > layer) return;
        int x0 = Math.max(o.getX(), centre.getX() - r), x1 = Math.min(o.getX() + p.sizeX() - 1, centre.getX() + r);
        int z0 = Math.max(o.getZ(), centre.getZ() - r), z1 = Math.min(o.getZ() + p.sizeZ() - 1, centre.getZ() + r);
        int[] s = new int[2];
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
            p.inverse(x - o.getX(), z - o.getZ(), s);
            int id = clip.get(s[0], ly, s[1]);
            if (id >= states.length || colors[id] == 0) continue;
            BlockState have = level.getBlockState(m.set(x, y, z));
            if (have.getBlock() == states[id].getBlock()) continue;
            boolean free = have.isAir() || have.canBeReplaced();
            if (!free && !cfg.ghostWrong) continue;
            if (free) nextMissing++; else nextWrong++;
            if (nextAt.size() >= MAX || free && cfg.layerMode != 1 && hidden(clip, s[0], ly, s[1])) continue;
            nextAt.add(BlockPos.asLong(x, y, z));
            nextColor.add(free ? colors[id] : 0);
        }
    }

    /** Buried on all six sides: drawing it would only cost time. */
    private static boolean hidden(Clip c, int x, int y, int z) {
        return x > 0 && y > 0 && z > 0 && x < c.sizeX - 1 && y < c.sizeY - 1 && z < c.sizeZ - 1
                && full(c.get(x - 1, y, z)) && full(c.get(x + 1, y, z)) && full(c.get(x, y - 1, z)) && full(c.get(x, y + 1, z)) && full(c.get(x, y, z - 1)) && full(c.get(x, y, z + 1));
    }

    private static boolean full(int id) { return id < states.length && colors[id] != 0 && states[id].canOcclude(); }
}
