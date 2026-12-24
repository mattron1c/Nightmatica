package dev.nightmatica.srv.paste;

import com.fastasyncworldedit.core.extent.LimitExtent;
import com.fastasyncworldedit.core.extent.clipboard.CPUOptimizedClipboard;
import com.fastasyncworldedit.core.extent.clipboard.DiskOptimizedClipboard;
import com.fastasyncworldedit.core.extent.filter.block.FilterBlock;
import com.fastasyncworldedit.core.queue.IQueueExtent;
import com.fastasyncworldedit.core.queue.implementation.ParallelQueueExtent;
import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEditException;
import com.sk89q.worldedit.entity.Entity;
import com.sk89q.worldedit.entity.metadata.EntityProperties;
import com.sk89q.worldedit.extent.Extent;
import com.sk89q.worldedit.extent.clipboard.BlockArrayClipboard;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.transform.BlockTransformExtent;
import com.sk89q.worldedit.function.entity.ExtentEntityCopy;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.function.pattern.AbstractPattern;
import com.sk89q.worldedit.function.visitor.EntityVisitor;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.math.Vector3;
import com.sk89q.worldedit.math.transform.AffineTransform;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.world.block.BaseBlock;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockTypes;
import com.sk89q.worldedit.world.block.BlockTypesCache;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

/**
 * Pastes a clipboard the way //set works: FAWE walks the target chunks on all its queue threads and asks
 * for the block of each position. Its own clipboard paste copies block by block on a single thread.
 * History, limits and //undo are the edit session's and work as for any other edit.
 */
final class FastPaste extends AbstractPattern {
    private final Clipboard clipboard;
    private final com.fastasyncworldedit.core.extent.clipboard.LinearClipboard blocks;
    private final AffineTransform transform;
    private final boolean turned, air;
    /** Target position to clipboard index position: row i is the source axis, then the offset. */
    private final int[] m = new int[12];
    private final int sizeX, sizeY, sizeZ;
    /** Turned states by ordinal; filled on demand (several threads may compute the same entry, which is harmless). */
    private final BlockState[] states;
    final LongAdder visited = new LongAdder(), placed = new LongAdder();
    private final BlockVector3 to;

    /** Whether this clipboard may be read by several threads at once (the memory-compressed one may not). */
    static boolean supports(Clipboard clipboard) {
        return clipboard instanceof BlockArrayClipboard array
                && (array.getParent() instanceof DiskOptimizedClipboard || array.getParent() instanceof CPUOptimizedClipboard);
    }

    /**
     * The FAWE queue this edit writes to, or null when a chunk-wise paste isn't safe. Everything between the
     * session and the queue is skipped by such a paste, so an unknown layer there (history with combine-stages
     * off, no fast-placement, another plugin's logger, a region limit) means FAWE must copy block by block.
     */
    static Extent queueOf(EditSession session) {
        Extent e = session.getExtent();
        boolean limited = false;
        for (int depth = 0; depth < 16; depth++) {
            if (e instanceof ParallelQueueExtent) return e;
            // queue.parallel-threads: 1 (or one CPU core); only its limit-free form, its volume check sits in LimitExtent
            if (e instanceof IQueueExtent<?>) return limited ? null : e;
            if (e == null || e.getClass() != LimitExtent.class) return null;
            limited = true;
            e = ((LimitExtent) e).getExtent();
        }
        return null;
    }

    FastPaste(Clipboard clipboard, AffineTransform transform, BlockVector3 to, boolean air) {
        this.clipboard = clipboard;
        this.blocks = (com.fastasyncworldedit.core.extent.clipboard.LinearClipboard) ((BlockArrayClipboard) clipboard).getParent();
        this.transform = transform;
        this.turned = !transform.isIdentity();
        this.air = air;
        this.to = to;
        BlockVector3 size = clipboard.getDimensions();
        sizeX = size.x(); sizeY = size.y(); sizeZ = size.z();
        states = turned ? new BlockState[BlockTypesCache.states.length] : null;
        var inverse = transform.inverse();
        Vector3 zero = inverse.apply(Vector3.ZERO);
        Vector3[] axes = {inverse.apply(Vector3.at(1, 0, 0)).subtract(zero), inverse.apply(Vector3.at(0, 1, 0)).subtract(zero),
                inverse.apply(Vector3.at(0, 0, 1)).subtract(zero)};
        for (int i = 0; i < 3; i++) {
            m[i] = (int) Math.round(axes[i].x());
            m[4 + i] = (int) Math.round(axes[i].y());
            m[8 + i] = (int) Math.round(axes[i].z());
        }
        BlockVector3 shift = clipboard.getOrigin().subtract(clipboard.getMinimumPoint());
        int[] base = {shift.x(), shift.y(), shift.z()};
        for (int r = 0; r < 3; r++) {
            m[r * 4 + 3] = base[r] - m[r * 4] * to.x() - m[r * 4 + 1] * to.y() - m[r * 4 + 2] * to.z();
        }
    }

    /** The box this paste covers in the world. */
    CuboidRegion target() {
        BlockVector3 a = forward(clipboard.getMinimumPoint()), b = forward(clipboard.getMaximumPoint());
        return new CuboidRegion(a.getMinimum(b), a.getMaximum(b));
    }

    private BlockVector3 forward(BlockVector3 p) {
        Vector3 v = transform.apply(p.subtract(clipboard.getOrigin()).toVector3());
        return to.add((int) Math.round(v.x()), (int) Math.round(v.y()), (int) Math.round(v.z()));
    }

    void run(EditSession session, boolean entities) throws WorldEditException {
        CuboidRegion box = target();
        int low = Math.max(box.getMinimumY(), session.getMinY()), high = Math.min(box.getMaximumY(), session.getMaxY());
        if (low <= high) {
            CuboidRegion region = new CuboidRegion(box.getMinimumPoint().withY(low), box.getMaximumPoint().withY(high));
            // a single queue has no chunk-wise setBlocks of its own, but it can run a filter
            if (queueOf(session) instanceof IQueueExtent<?> single) single.apply(region, this, true);
            else session.setBlocks((com.sk89q.worldedit.regions.Region) region, this);
            // FAWE only logs what goes wrong on its threads, so a stopped edit would look finished
            long expected = region.getVolume();
            if (visited.sum() < expected) {
                throw new IllegalStateException("FAWE stopped after " + String.format("%,d of %,d", visited.sum(), expected)
                        + " blocks (an edit limit, or an error in the console)");
            }
        }
        if (!entities) return;
        List<Entity> list = new ArrayList<>(clipboard.getEntities(clipboard.getRegion()));
        list.removeIf(e -> {
            EntityProperties p = e.getFacet(EntityProperties.class);
            return p != null && !p.isPasteable();
        });
        if (list.isEmpty()) return;
        Operations.complete(new EntityVisitor(list.iterator(), new ExtentEntityCopy(clipboard,
                clipboard.getOrigin().toVector3(), session, to.toVector3(), transform)));
    }

    @Override
    public void applyBlock(FilterBlock block) {
        visited.increment();
        int wx = block.x(), wy = block.y(), wz = block.z();
        int x = m[0] * wx + m[1] * wy + m[2] * wz + m[3];
        int y = m[4] * wx + m[5] * wy + m[6] * wz + m[7];
        int z = m[8] * wx + m[9] * wy + m[10] * wz + m[11];
        if (x < 0 || y < 0 || z < 0 || x >= sizeX || y >= sizeY || z >= sizeZ) return;
        BlockState state = blocks.getBlock(x, y, z);
        // spots a clipboard never set read as "reserved", which FAWE takes as "leave this block alone"
        if (state.getOrdinal() == 0) state = BlockTypes.AIR.getDefaultState();
        if (state.getMaterial().isAir()) {
            if (!air) return;
            block.setBlock(state);
        } else if (state.getMaterial().hasContainer()) {
            BaseBlock full = blocks.getFullBlock(x, y, z);
            block.setFullBlock(turned ? BlockTransformExtent.transform(full, transform) : full);
        } else {
            block.setBlock(turned ? turn(state) : state);
        }
        placed.increment();
    }

    private BlockState turn(BlockState state) {
        int ordinal = state.getOrdinal();
        BlockState out = states[ordinal];
        if (out == null) states[ordinal] = out = BlockTransformExtent.transform(state, transform);
        return out;
    }

    @Override
    public BaseBlock applyBlock(BlockVector3 position) {
        throw new UnsupportedOperationException("only used through filters");
    }
}
