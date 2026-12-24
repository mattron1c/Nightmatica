package dev.nightmatica.paste;

import dev.nightmatica.schematic.Clip;
import net.minecraft.core.BlockPos;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

/** What the world looked like before each paste, so it can be put back. */
public final class UndoStack {
    private UndoStack() {}

    public static final class Record {
        public final Clip before;
        public final BlockPos min;
        public final String dimension;
        public final String label;
        public final List<UUID> spawned = new ArrayList<>();
        public final long time = System.currentTimeMillis();
        /** Which undo-clip sections were really captured; others must not be touched by the undo. */
        public boolean[] captured;
        /** False while a stopped paste is still putting its last blocks and their backup away. */
        public java.util.function.BooleanSupplier ready = () -> true;

        public Record(Clip before, BlockPos min, String dimension, String label) {
            this.before = before;
            this.min = min;
            this.dimension = dimension;
            this.label = label;
        }
    }

    private static final Deque<Record> STACK = new ArrayDeque<>();
    private static final int MAX = 5;

    public static synchronized void push(Record r) {
        STACK.push(r);
        while (STACK.size() > MAX) STACK.removeLast();
    }

    /** Another world: its blocks must never be mixed with this one's. */
    public static synchronized void clear() { STACK.clear(); }
    public static synchronized Record pop() { return STACK.poll(); }
    public static synchronized Record peek() { return STACK.peek(); }
    public static synchronized int size() { return STACK.size(); }
}
