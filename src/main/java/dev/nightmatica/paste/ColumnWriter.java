package dev.nightmatica.paste;

import dev.nightmatica.Nightmatica;
import dev.nightmatica.compat.Chunks;
import dev.nightmatica.compat.Ents;
import dev.nightmatica.compat.MC;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * Writes blocks of one loaded chunk straight into its sections and settles everything that depends on
 * them once at the end: heightmaps, light, block entities, points of interest, and one packet for the
 * players watching. Nothing updates its neighbours, drops items or starts flowing.
 */
final class ColumnWriter {
    private static final EnumSet<Heightmap.Types> MAPS = EnumSet.of(Heightmap.Types.MOTION_BLOCKING,
            Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, Heightmap.Types.OCEAN_FLOOR, Heightmap.Types.WORLD_SURFACE);
    /** Up to this many changes the game's own small update packets are cheaper than a whole chunk. */
    private static final int SMALL = 512;

    private final ServerLevel level;
    private final LevelChunk chunk;
    private final LevelChunkSection[] sections;
    private final boolean[] wasEmpty;
    private final int baseX, baseZ, minY;
    private final LongArrayList light = new LongArrayList(), glowed = new LongArrayList(), changed = new LongArrayList();
    private final BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
    private long count;

    ColumnWriter(ServerLevel level, LevelChunk chunk) {
        this.level = level;
        this.chunk = chunk;
        this.sections = chunk.getSections();
        this.baseX = MC.chunkX(chunk.getPos()) << 4;
        this.baseZ = MC.chunkZ(chunk.getPos()) << 4;
        this.minY = MC.minY(level);
        wasEmpty = new boolean[sections.length];
        for (int i = 0; i < sections.length; i++) wasEmpty[i] = sections[i].hasOnlyAir();
    }

    long count() { return count; }

    private BlockState get(int x, int y, int z) {
        return sections[(y - minY) >> 4].getBlockState(x & 15, y & 15, z & 15);
    }

    /** What one world section should become: {@code ids} (y, z, x order; {@link #LEAVE} = keep), or one id for the whole section. */
    record Want(int uniform, char[] ids) {}
    static final char LEAVE = 0xFFFF;

    private record Swap(int x, int y, int z, BlockState old, BlockState now) {}
    /** Changes that touch block entities or points of interest; settled on the server thread by {@link #finish}. */
    private final List<Swap> swaps = new ArrayList<>();

    /**
     * Writes all sections of this chunk. Only touches this chunk's own block storage, so several chunks may
     * be written at the same time while the server thread waits for them.
     *
     * @param wants one entry per section from the bottom of the world, null = nothing to do there
     */
    void write(Want[] wants, BlockState[] palette, int replaceMode) {
        for (int i = 0; i < wants.length && i < sections.length; i++) {
            if (wants[i] != null) section(i, wants[i], palette, replaceMode);
        }
        if (count == 0) return;
        Heightmap.primeHeightmaps(chunk, MAPS);
        if (!light.isEmpty() || !glowed.isEmpty()) {
            chunk.getSkyLightSources().fillFrom(chunk);
            int n = 0;
            for (int i = 0; i < light.size(); i++) {
                long p = light.getLong(i);
                if (!buried(BlockPos.getX(p), BlockPos.getY(p), BlockPos.getZ(p))) light.set(n++, p);
            }
            light.size(n);
        }
    }

    private void section(int index, Want want, BlockState[] palette, int replaceMode) {
        LevelChunkSection sec = sections[index];
        char[] ids = want.ids;
        BlockState st = ids == null ? palette[want.uniform] : null;
        if (st != null) {
            BlockState all = st;
            if (st.isAir() && sec.hasOnlyAir()) return;
            if (!sec.getStates().maybeHas(s -> s != all)) return;
        }
        var states = sec.getStates();
        int y0 = minY + (index << 4);
        long before = count;
        for (int i = 0; i < 4096; i++) {
            if (ids != null) {
                char id = ids[i];
                if (id == LEAVE) continue;
                st = palette[id];
            }
            int x = i & 15, z = (i >> 4) & 15, y = i >> 8;
            BlockState old = states.get(x, y, z);
            if (old == st) continue;
            if (replaceMode != 0 && (replaceMode == 1) != old.isAir()) continue;
            states.getAndSetUnchecked(x, y, z, st);
            count++;
            int wx = baseX + x, wy = y0 + y, wz = baseZ + z;
            long p = BlockPos.asLong(wx, wy, wz);
            if (changed.size() <= SMALL) changed.add(p);
            if (Chunks.lightDiffers(chunk, mp.set(wx, wy, wz), old, st)) (old.getLightEmission() > 0 ? glowed : light).add(p);
            if (old.hasBlockEntity() || st.hasBlockEntity() || Chunks.hasPoi(old) || Chunks.hasPoi(st)) swaps.add(new Swap(wx, wy, wz, old, st));
        }
        if (count != before) sec.recalcBlockCounts();
    }

    /** Server thread: loads block entity data into a block of this chunk; {@code st} is what the paste wanted there. */
    void data(BlockPos p, BlockState st, CompoundTag tag, boolean onlyNew) {
        if (onlyNew) {
            boolean placed = false;
            for (Swap s : swaps) if (s.x == p.getX() && s.y == p.getY() && s.z == p.getZ()) { placed = true; break; }
            if (!placed) return;
        }
        if (get(p.getX(), p.getY(), p.getZ()) == st) blockEntity(p, st, tag, false);
    }

    @SuppressWarnings("deprecation")
    private void blockEntity(BlockPos p, BlockState st, CompoundTag tag, boolean moved) {
        try {
            BlockEntity e = chunk.getBlockEntity(p, LevelChunk.EntityCreationType.CHECK);
            if (e != null && !e.getType().isValid(st)) { chunk.removeBlockEntity(p); e = null; }
            boolean fresh = e == null;
            if (fresh) {
                e = ((EntityBlock) st.getBlock()).newBlockEntity(p, st);
                if (e == null) return;
            } else if (moved) {
                // taken out and put back, so its ticker matches the new state
                chunk.removeBlockEntity(p);
                e.setBlockState(st);
            }
            if (tag != null) {
                CompoundTag t = tag.copy();
                t.putInt("x", p.getX()); t.putInt("y", p.getY()); t.putInt("z", p.getZ());
                Ents.load(e, t, level);
                if (changed.size() <= SMALL) changed.add(p.asLong());
            }
            if (fresh || moved) chunk.addAndRegisterBlockEntity(e);
        } catch (Throwable t) {
            Nightmatica.LOG.warn("Could not load block entity at {}: {}", p, t.toString());
        }
    }

    /** Server thread: block entities and points of interest of what {@link #write} changed. */
    void settle() {
        for (Swap s : swaps) {
            BlockPos p = new BlockPos(s.x, s.y, s.z);
            Chunks.poi(level, p, s.old, s.now);
            if (s.old.hasBlockEntity() && !s.old.is(s.now.getBlock())) chunk.removeBlockEntity(p);
            if (s.now.hasBlockEntity()) blockEntity(p, s.now, null, true);
        }
    }

    /** Server thread, last: light and the players' view. */
    void finish() {
        if (changed.isEmpty()) return;
        MC.markUnsaved(chunk);
        LevelLightEngine engine = level.getChunkSource().getLightEngine();
        for (int i = 0; i < sections.length; i++) {
            boolean empty = sections[i].hasOnlyAir();
            if (empty != wasEmpty[i]) engine.updateSectionStatus(SectionPos.of(chunk.getPos(), (minY >> 4) + i), empty);
        }
        if (!light.isEmpty() || !glowed.isEmpty()) {
            for (int i = 0; i < glowed.size(); i++) engine.checkBlock(BlockPos.of(glowed.getLong(i)));
            for (int i = 0; i < light.size(); i++) engine.checkBlock(BlockPos.of(light.getLong(i)));
        }
        if (changed.size() <= SMALL) {
            for (int i = 0; i < changed.size(); i++) level.getChunkSource().blockChanged(BlockPos.of(changed.getLong(i)));
        } else {
            var watching = level.getChunkSource().chunkMap.getPlayers(chunk.getPos(), false);
            if (!watching.isEmpty()) {
                var packet = new ClientboundLevelChunkWithLightPacket(chunk, engine, null, null);
                for (ServerPlayer p : watching) p.connection.send(packet);
            }
        }
    }

    /**
     * Inside solid ground nobody can see the light level and none can leave, so it needs no update. This is
     * what keeps pasting terrain from queueing millions of light updates.
     */
    private boolean buried(int x, int y, int z) {
        int lx = x - baseX, lz = z - baseZ;
        if (lx == 0 || lz == 0 || lx == 15 || lz == 15 || y <= minY || y >= minY + sections.length * 16 - 1) return false;
        return Chunks.solid(get(x, y, z)) && Chunks.solid(get(x, y + 1, z)) && Chunks.solid(get(x, y - 1, z))
                && Chunks.solid(get(x + 1, y, z)) && Chunks.solid(get(x - 1, y, z))
                && Chunks.solid(get(x, y, z + 1)) && Chunks.solid(get(x, y, z - 1));
    }
}
