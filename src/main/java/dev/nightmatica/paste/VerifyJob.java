package dev.nightmatica.paste;

import dev.nightmatica.compat.MC;
import dev.nightmatica.Nightmatica;
import dev.nightmatica.job.Job;
import dev.nightmatica.schematic.Clip;
import dev.nightmatica.util.Fmt;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Compares the placed schematic with the world (loaded chunks only) and remembers where they differ,
 * so the overlay can outline missing / wrong / extra blocks. Handy after pasting a rotation map.
 */
public final class VerifyJob extends Job {
    public static final int MAX_MARKS = 20_000;

    public record Result(String name, String dimension, long checked, long missing, long wrong, long extra, long unloaded,
                         LongArrayList missingAt, LongArrayList wrongAt, LongArrayList extraAt, long time) {
        public long total() { return missing + wrong + extra; }
    }

    /** Last finished result; drawn by the world overlay until cleared. */
    public static volatile Result last;

    private final Placement pl;
    private final ClientLevel level;
    private final BlockState[] tpal;
    private final boolean checkAir;
    private int y, z;
    private long checked, missing, wrong, extra, unloaded;
    private final LongArrayList missingAt = new LongArrayList(), wrongAt = new LongArrayList(), extraAt = new LongArrayList();
    private final BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
    private final int[] o = new int[2];

    public VerifyJob(Placement pl, boolean checkAir) {
        super("Verify " + pl.name);
        this.pl = pl;
        this.level = Minecraft.getInstance().level;
        this.tpal = pl.transformedPalette();
        this.checkAir = checkAir;
        this.total = (long) pl.clip.sizeY * pl.clip.sizeZ;
        this.stage = "Comparing with the world";
    }

    @Override
    public void tick(long deadline) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != level) { finish(State.CANCELLED, "World changed"); return; }
        Clip c = pl.clip;
        while (y < c.sizeY) {
            if (System.nanoTime() > deadline) break;
            // one source row (x = 0..sizeX) per step
            for (int x = 0; x < c.sizeX; x++) {
                int id = c.get(x, y, z);
                BlockState want = tpal[id];
                pl.forward(x, z, o);
                int wx = pl.origin.getX() + o[0], wy = pl.origin.getY() + y, wz = pl.origin.getZ() + o[1];
                if (wy < MC.minY(level) || wy > MC.maxY(level)) continue;
                LevelChunk ch = level.getChunkSource().getChunk(wx >> 4, wz >> 4, ChunkStatus.FULL, false);
                if (ch == null || ch.isEmpty()) { unloaded++; continue; }
                mp.set(wx, wy, wz);
                BlockState have = ch.getBlockState(mp);
                checked++;
                if (have == want) continue;
                boolean wantAir = want.isAir(), haveAir = have.isAir();
                if (wantAir && haveAir) continue;
                if (wantAir) {
                    if (!checkAir) continue;
                    extra++;
                    if (extraAt.size() < MAX_MARKS) extraAt.add(mp.asLong());
                } else if (haveAir) {
                    missing++;
                    if (missingAt.size() < MAX_MARKS) missingAt.add(mp.asLong());
                } else {
                    wrong++;
                    if (wrongAt.size() < MAX_MARKS) wrongAt.add(mp.asLong());
                }
            }
            if (++z >= c.sizeZ) { z = 0; y++; }
            done = (long) y * c.sizeZ + z;
        }
        detail = Fmt.compact(missing) + " missing · " + Fmt.compact(wrong) + " wrong · " + Fmt.compact(extra) + " extra";
        if (y >= c.sizeY) {
            Result r = new Result(pl.name, MC.dim(level), checked, missing, wrong, extra, unloaded,
                    missingAt, wrongAt, extraAt, System.currentTimeMillis());
            last = r;
            String msg = r.total() == 0
                    ? "Perfect match: " + Fmt.num(checked) + " blocks checked" + (unloaded > 0 ? " (" + Fmt.compact(unloaded) + " in unloaded chunks skipped)" : "")
                    : Fmt.num(missing) + " missing, " + Fmt.num(wrong) + " wrong, " + Fmt.num(extra) + " extra of " + Fmt.num(checked) + " checked";
            finish(State.DONE, msg);
            if (r.total() == 0) Nightmatica.good("Verify " + pl.name + ": " + msg);
            else Nightmatica.warn("Verify " + pl.name + ": " + msg + ". They are outlined in the world (red = missing, orange = wrong, blue = extra).");
        }
    }
}
