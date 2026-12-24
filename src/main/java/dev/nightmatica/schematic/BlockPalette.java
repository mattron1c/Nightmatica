package dev.nightmatica.schematic;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** Global palette of a clip. Id 0 is always air. Safe to call {@link #idOf} from several capture threads. */
public final class BlockPalette {
    private final List<BlockState> states = new ArrayList<>();
    private final IdentityHashMap<BlockState, Integer> ids = new IdentityHashMap<>();

    public BlockPalette() {
        idOf(Blocks.AIR.defaultBlockState());
    }

    public synchronized int idOf(BlockState state) {
        Integer id = ids.get(state);
        if (id != null) return id;
        int n = states.size();
        if (n >= 65535) throw new IllegalStateException("More than 65535 distinct block states in one schematic");
        states.add(state);
        ids.put(state, n);
        return n;
    }

    /** Appends without de-duplicating (readers keep the file's own ids this way). */
    public synchronized int addRaw(BlockState state) {
        int n = states.size();
        states.add(state);
        ids.putIfAbsent(state, n);
        return n;
    }

    public synchronized BlockState get(int id) {
        return id < states.size() ? states.get(id) : Blocks.AIR.defaultBlockState();
    }

    public synchronized int size() { return states.size(); }

    public synchronized List<BlockState> snapshot() { return new ArrayList<>(states); }

    public static BlockPalette ofRaw(List<BlockState> list) {
        BlockPalette p = new BlockPalette();
        p.states.clear();
        p.ids.clear();
        for (BlockState s : list) p.addRaw(s);
        if (p.states.isEmpty()) p.addRaw(Blocks.AIR.defaultBlockState());
        return p;
    }

    /** Cheap per-thread cache in front of the synchronized map. */
    public static final class Cache {
        private final BlockPalette palette;
        private final IdentityHashMap<BlockState, Integer> local = new IdentityHashMap<>();
        public Cache(BlockPalette palette) { this.palette = palette; }
        public int idOf(BlockState s) {
            Integer id = local.get(s);
            if (id == null) {
                id = palette.idOf(s);
                local.put(s, id);
            }
            return id;
        }
    }
}
