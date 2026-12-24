package dev.nightmatica.paste;

import dev.nightmatica.compat.Chunks;
import dev.nightmatica.compat.Ents;
import dev.nightmatica.compat.MC;
import dev.nightmatica.compat.Nbts;
import dev.nightmatica.NmConfig;
import dev.nightmatica.Nightmatica;
import dev.nightmatica.capture.AutoTour;
import dev.nightmatica.capture.ContainerMemory;
import dev.nightmatica.capture.EntityGrab;
import dev.nightmatica.capture.SectionGrab;
import dev.nightmatica.io.StateCodec;
import dev.nightmatica.job.Job;
import dev.nightmatica.schematic.Clip;
import dev.nightmatica.util.Cmd;
import dev.nightmatica.util.Fmt;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pastes a {@link Placement}. Three back-ends share one cell loop:
 * <ul>
 *   <li>DIRECT - singleplayer: whole chunk columns are written straight into the integrated server's
 *       world (see {@link ColumnWriter}), using the spare time between its ticks.</li>
 *   <li>COMMANDS - servers where you are OP: each 32³ cell is merged into the fewest
 *       {@code /fill ... strict} boxes, block entities use {@code /setblock} with their NBT and entities
 *       use {@code /summon}. Only cells whose chunks are loaded are sent (the server needs them too).</li>
 *   <li>WORLDEDIT - like COMMANDS, but with 64³ cells and {@code //set} for boxes too big for /fill;
 *       FastAsyncWorldEdit runs those asynchronously.</li>
 * </ul>
 * Before a cell is touched, its current blocks are copied into an undo clip.
 */
public final class PasteJob extends Job {
    public enum Mode { DIRECT, COMMANDS, WORLDEDIT }

    private static final AtomicInteger COMMAND_JOBS = new AtomicInteger();

    private record Queued(String cmd, int cost) {}

    public final Mode mode;
    private final Placement pl;
    private final BlockPos tmin, tmax;
    private final int cell;
    private final boolean pasteAir, skipIdentical, pasteBE, pasteEntities;
    private final int fluidMode, replaceMode;
    private final BlockState[] tpal;
    private final boolean[] isAir, isFluid, isSource, hasBEBlock;
    private final String[] stateStr;
    /** Ids the settings say to skip (air when not pasting air, filtered fluids). */
    private final boolean[] leave;
    /** DIRECT: positions with block entity data, by chunk. */
    private final Long2ObjectOpenHashMap<List<BlockPos>> beByChunk = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<CompoundTag> worldBE = new Long2ObjectOpenHashMap<>();
    private final List<CompoundTag> worldEntities = new ArrayList<>();
    private final ClientLevel clientLevel;
    private final ServerLevel serverLevel;
    private final String dim;

    private final int[] cellX, cellY, cellZ;
    private int cellsLeft;
    private final int cellsTotal;
    private final ArrayDeque<Queued> queue = new ArrayDeque<>();
    private int entityIndex;

    private final Clip undo;
    private final boolean[] undoDone;
    private final UndoStack.Record undoRecord;
    private final AtomicInteger inWorkers = new AtomicInteger();
    private final List<UUID> removeOnStart;
    private final List<UUID> toRemove;
    private int removeTries;
    /** DIRECT undo: written chunks whose entities may still be loading. */
    private final List<LevelChunk> touched = new ArrayList<>();
    private boolean removedOld;

    private final AutoTour tour;
    private CompletableFuture<Void> serverBatch;
    /** DIRECT: columns still to load (nearest the player last), and loaded ones waiting to be written. */
    private final LongArrayList columns = new LongArrayList();
    private final java.util.concurrent.ConcurrentLinkedQueue<Column> ready = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final AtomicInteger loading = new AtomicInteger();
    private final java.util.concurrent.atomic.AtomicBoolean writing = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile int columnsLeft;
    private volatile Throwable directError;
    private boolean commandJobCounted;
    private volatile long placed;
    private long commands, skippedLong, cellsDone;
    private int phase; // 0 cells, 1 entities, 2 drain queue, 3 finishing
    private final boolean isUndo;

    private boolean[] onlySections;

    public PasteJob(Placement pl, Mode mode, boolean isUndo, List<UUID> removeOnStart) {
        this(pl, mode, isUndo, removeOnStart, false);
    }

    /** {@code clear}: the placement is all air and is written as air whatever the paste settings say. */
    public PasteJob(Placement pl, Mode mode, boolean isUndo, List<UUID> removeOnStart, boolean clear) {
        super((isUndo ? "Undo " : clear ? "Clear " : "Paste ") + pl.name);
        this.pl = pl;
        this.mode = mode;
        this.isUndo = isUndo;
        this.removeOnStart = removeOnStart == null ? List.of() : removeOnStart;
        this.toRemove = new ArrayList<>(this.removeOnStart);
        NmConfig cfg = NmConfig.get();
        Minecraft mc = Minecraft.getInstance();
        this.clientLevel = mc.level;
        this.dim = MC.dim(mc.level);
        var integrated = mc.getSingleplayerServer();
        this.serverLevel = mode == Mode.DIRECT && integrated != null ? integrated.getLevel(mc.level.dimension()) : null;
        if (mode == Mode.DIRECT && serverLevel == null) throw new IllegalStateException("Direct paste needs singleplayer");
        boolean plain = isUndo || clear;
        boolean everything = plain || cfg.fullReplace;
        this.pasteAir = everything || cfg.pasteAir;
        this.skipIdentical = cfg.skipIdentical || plain;
        this.pasteBE = isUndo || (!clear && cfg.pasteBlockEntities);
        this.pasteEntities = !plain && cfg.pasteEntities;
        this.fluidMode = everything ? 0 : cfg.fluidMode;
        this.replaceMode = everything ? 0 : cfg.replaceMode;
        this.cell = mode == Mode.DIRECT ? 16 : mode == Mode.WORLDEDIT ? 64 : 32;

        this.tmin = pl.min();
        BlockPos mx = pl.max();
        int minY = MC.minY(mc.level), maxY = MC.maxY(mc.level);
        this.tmax = new BlockPos(mx.getX(), Math.min(maxY, mx.getY()), mx.getZ());
        if (tmin.getY() > tmax.getY() || tmax.getY() < minY) throw new IllegalStateException("Placement is outside the world height");

        this.tpal = pl.transformedPalette();
        int n = tpal.length;
        isAir = new boolean[n]; isFluid = new boolean[n]; isSource = new boolean[n]; hasBEBlock = new boolean[n];
        stateStr = new String[n];
        leave = new boolean[n];
        for (int i = 0; i < n; i++) {
            BlockState s = tpal[i];
            isAir[i] = s.isAir();
            isFluid[i] = s.getBlock() instanceof LiquidBlock;
            isSource[i] = s.getFluidState().isSource();
            hasBEBlock[i] = s.hasBlockEntity();
            leave[i] = isAir[i] && !pasteAir || isFluid[i] && (fluidMode == 2 || fluidMode == 1 && !isSource[i]);
        }
        if (pasteBE) {
            for (Long2ObjectMap.Entry<CompoundTag> e : pl.clip.blockEntities.long2ObjectEntrySet()) {
                long k = e.getLongKey();
                BlockPos w = pl.toWorld(Clip.keyX(k), Clip.keyY(k), Clip.keyZ(k));
                if (w.getY() < minY || w.getY() > maxY) continue;
                worldBE.put(w.asLong(), e.getValue());
                if (mode == Mode.DIRECT) beByChunk.computeIfAbsent(MC.chunkKey(w.getX() >> 4, w.getZ() >> 4), x -> new ArrayList<>()).add(w);
            }
        }
        if (pasteEntities) for (CompoundTag t : pl.clip.entities) worldEntities.add(pl.worldEntity(t));

        int cx0 = Math.floorDiv(tmin.getX(), cell), cx1 = Math.floorDiv(tmax.getX(), cell);
        int cy0 = Math.floorDiv(Math.max(minY, tmin.getY()), cell), cy1 = Math.floorDiv(tmax.getY(), cell);
        int cz0 = Math.floorDiv(tmin.getZ(), cell), cz1 = Math.floorDiv(tmax.getZ(), cell);
        int count = (cx1 - cx0 + 1) * (cy1 - cy0 + 1) * (cz1 - cz0 + 1);
        cellX = new int[count]; cellY = new int[count]; cellZ = new int[count];
        int i = 0;
        // Bottom-up so supporting blocks exist first (matters only if a server re-enables updates).
        for (int cy = cy0; cy <= cy1; cy++) for (int cz = cz0; cz <= cz1; cz++) for (int cx = cx0; cx <= cx1; cx++) {
            cellX[i] = cx; cellY[i] = cy; cellZ[i] = cz; i++;
        }
        cellsLeft = count;
        cellsTotal = count;
        total = count;
        if (mode == Mode.DIRECT) {
            for (int cx = cx0; cx <= cx1; cx++) for (int cz = cz0; cz <= cz1; cz++) columns.add(MC.chunkKey(cx, cz));
            int px = mc.player.getBlockX() >> 4, pz = mc.player.getBlockZ() >> 4;
            columns.unstableSort((a, b) -> Long.compare(dist(b, px, pz), dist(a, px, pz)));
            columnsLeft = columns.size();
            total = columnsLeft;
        }

        this.undo = SectionGrab.alignedClip(tmin, tmax);
        this.undo.meta.name = "undo-" + pl.name;
        this.undoDone = new boolean[undo.sections.length];
        this.undoRecord = new UndoStack.Record(undo, tmin, dim, pl.name);
        this.undoRecord.captured = undoDone;
        this.undoRecord.ready = () -> inWorkers.get() == 0 && !writing.get();
        this.tour = mode != Mode.DIRECT && cfg.pasteAutoTour ? new AutoTour() : null;
        stage = switch (mode) {
            case DIRECT -> "Placing blocks (singleplayer, direct)";
            case COMMANDS -> "Sending /fill commands";
            case WORLDEDIT -> "Sending commands (WorldEdit accelerated)";
        };
        if (mode != Mode.DIRECT) { COMMAND_JOBS.incrementAndGet(); commandJobCounted = true; }
    }

    public static boolean commandPasteRunning() { return COMMAND_JOBS.get() > 0; }

    public static Mode autoMode() {
        Minecraft mc = Minecraft.getInstance();
        int pref = NmConfig.get().pasteMode;
        boolean sp = mc.getSingleplayerServer() != null;
        if (pref == 1 && sp) return Mode.DIRECT;
        if (pref == 2) return Mode.COMMANDS;
        if (pref == 3) return Cmd.worldEdit() ? Mode.WORLDEDIT : Mode.COMMANDS;
        if (sp) return Mode.DIRECT;
        return Cmd.worldEdit() ? Mode.WORLDEDIT : Mode.COMMANDS;
    }

    /** Why this mode cannot run right now, or null. */
    public static String blocker(Mode m) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return "Not in a world";
        if (m == Mode.DIRECT) {
            if (mc.getSingleplayerServer() == null) return "Direct paste only works in singleplayer";
            if (!Cmd.isOp()) return "Turn on cheats (Open to LAN → Allow Cheats) to paste in singleplayer";
            return null;
        }
        if (!Cmd.isOp()) return "Pasting on a server needs OP (permission level 2) for /fill and /setblock";
        return null;
    }

    public long placedBlocks() { return placed; }
    public long commandsSent() { return commands; }

    @Override
    public void tick(long deadline) {
        if (!removedOld) {
            removedOld = true;
            if (mode != Mode.DIRECT) removeEntities(removeOnStart);
        }
        if (mode == Mode.DIRECT) tickDirect(deadline);
        else tickCommands(deadline);
    }

    // ------------------------------------------------------------------ direct (singleplayer)

    private void tickDirect(long deadline) {
        if (serverBatch != null && !serverBatch.isDone()) return;
        if (serverBatch != null) serverBatch.join();
        if (directError != null) throw new RuntimeException(directError);
        if (phase == 0 && columnsLeft == 0) phase = 1;
        if (phase == 1 && !toRemove.isEmpty() && removeTries++ < 60) {
            // entities of a chunk arrive a little after its blocks, so ask again until all were there
            stage = "Removing pasted entities";
            serverBatch = serverLevel.getServer().submit(() -> {
                touched.removeIf(c -> Chunks.entitiesLoaded(serverLevel, c));
                boolean all = touched.isEmpty();
                toRemove.removeIf(u -> {
                    Entity e = serverLevel.getEntity(u);
                    if (e != null) e.discard();
                    return e != null || all; // everything is loaded: what is not here is gone
                });
                return null;
            });
            return;
        }
        if (phase == 1) {
            if (entityIndex >= worldEntities.size()) { phase = 3; }
            else {
                stage = "Spawning entities";
                serverBatch = serverLevel.getServer().submit(() -> {
                    while (entityIndex < worldEntities.size()) spawnDirect(worldEntities.get(entityIndex++));
                    return null;
                });
                return;
            }
        }
        if (phase == 3) {
            if (inWorkers.get() == 0) complete();
            return;
        }
        while (!columns.isEmpty() && loading.get() < 48 && ready.size() < 96) {
            long k = columns.popLong();
            loading.incrementAndGet();
            // the wanted blocks are worked out while the chunk loads
            CompletableFuture<ColumnWriter.Want[]> wants = CompletableFuture.supplyAsync(() -> wants((int) k, (int) (k >> 32)), Nightmatica.pool());
            Chunks.load(serverLevel, (int) k, (int) (k >> 32), c -> wants.whenComplete((w, t) -> {
                if (t != null) { directError = t; return; }
                ready.add(new Column(c, w));
                if (writing.compareAndSet(false, true)) Chunks.later(serverLevel, this::writeSlice);
            })).whenComplete((v, t) -> {
                loading.decrementAndGet();
                if (t != null) directError = t;
            });
        }
        done = total - columnsLeft;
        detail = Fmt.num(placed) + " blocks placed · " + Fmt.num(columnsLeft) + " chunks left";
    }

    private static long dist(long k, int x, int z) {
        long dx = (int) k - x, dz = (int) (k >> 32) - z;
        return dx * dx + dz * dz;
    }

    /** Server thread: writes loaded columns for a moment, then lets the game tick. */
    private void writeSlice() {
        try {
            long end = System.nanoTime() + NmConfig.get().worldSliceNs();
            List<Column> batch = new ArrayList<>();
            while (!cancelled() && System.nanoTime() < end && !ready.isEmpty()) {
                batch.clear();
                for (Column c; batch.size() < BATCH && (c = ready.poll()) != null; ) batch.add(c);
                writeColumns(batch);
                cellsDone += batch.size();
                columnsLeft -= batch.size();
            }
        } catch (Throwable t) {
            directError = t;
            ready.clear();
        }
        if (!ready.isEmpty() && !cancelled()) { Chunks.later(serverLevel, this::writeSlice); return; }
        writing.set(false);
        if (!ready.isEmpty() && !cancelled() && writing.compareAndSet(false, true)) Chunks.later(serverLevel, this::writeSlice);
    }

    private record Column(LevelChunk chunk, ColumnWriter.Want[] wants) {}
    private static final int BATCH = 16;

    /** What this paste wants in one chunk, section by section. Reads only the schematic, so it runs on any thread. */
    private ColumnWriter.Want[] wants(int cx, int cz) {
        int x0 = Math.max(tmin.getX(), cx << 4), x1 = Math.min(tmax.getX(), (cx << 4) + 15);
        int z0 = Math.max(tmin.getZ(), cz << 4), z1 = Math.min(tmax.getZ(), (cz << 4) + 15);
        int bottom = MC.minY(serverLevel), y0 = Math.max(tmin.getY(), bottom), y1 = tmax.getY();
        ColumnWriter.Want[] out = new ColumnWriter.Want[(y1 - bottom >> 4) + 1];
        Clip clip = pl.clip;
        int ox = tmin.getX(), oy = tmin.getY(), oz = tmin.getZ();
        int[] a = new int[2], b = new int[2];
        pl.inverse(x0 - ox, z0 - oz, a);
        pl.inverse(x1 - ox, z1 - oz, b);
        int sx0 = Math.min(a[0], b[0]) + clip.offX >> 4, sx1 = Math.max(a[0], b[0]) + clip.offX >> 4;
        int sz0 = Math.min(a[1], b[1]) + clip.offZ >> 4, sz1 = Math.max(a[1], b[1]) + clip.offZ >> 4;
        for (int ya = y0; ya <= y1; ya = (ya | 15) + 1) {
            int yb = Math.min(y1, ya | 15);
            if (onlySections != null) {
                int si = SectionGrab.clipIndex(clip, tmin, cx, ya >> 4, cz);
                if (si < 0 || !onlySections[si]) continue;
            }
            int same = same(clip, sx0, sx1, ya - oy + clip.offY >> 4, yb - oy + clip.offY >> 4, sz0, sz1);
            if (same >= 0 && leave[same]) continue;
            int at = ya - bottom >> 4;
            boolean whole = x1 - x0 == 15 && z1 - z0 == 15 && yb - ya == 15;
            if (same >= 0 && whole) { out[at] = new ColumnWriter.Want(same, null); continue; }
            char[] ids = new char[4096];
            if (!whole) java.util.Arrays.fill(ids, ColumnWriter.LEAVE);
            for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
                pl.inverse(x - ox, z - oz, a);
                int column = (z & 15) << 4 | x & 15;
                for (int y = ya; y <= yb; y++) {
                    int id = same >= 0 ? same : clip.get(a[0], y - oy, a[1]);
                    ids[(y & 15) << 8 | column] = leave[id] ? ColumnWriter.LEAVE : (char) id;
                }
            }
            out[at] = new ColumnWriter.Want(0, ids);
        }
        return out;
    }

    /** The one id all these schematic sections are made of, or -1. */
    private static int same(Clip clip, int x0, int x1, int y0, int y1, int z0, int z1) {
        int id = -1;
        for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
            var s = clip.section(x, y, z);
            if (!s.isUniform() || id >= 0 && s.uniformId() != id) return -1;
            id = s.uniformId();
        }
        return id;
    }

    /** Server thread: copies the old blocks for undo, has all cores write the chunks, then settles the rest. */
    private void writeColumns(List<Column> batch) {
        List<ColumnWriter> writers = new ArrayList<>(batch.size());
        List<Runnable> work = new ArrayList<>(batch.size());
        for (Column c : batch) {
            int cx = MC.chunkX(c.chunk.getPos()), cz = MC.chunkZ(c.chunk.getPos());
            captureUndo(serverLevel, Math.max(tmin.getX(), cx << 4), Math.max(tmin.getY(), MC.minY(serverLevel)), Math.max(tmin.getZ(), cz << 4),
                    Math.min(tmax.getX(), (cx << 4) + 15), tmax.getY(), Math.min(tmax.getZ(), (cz << 4) + 15));
            ColumnWriter w = new ColumnWriter(serverLevel, c.chunk);
            writers.add(w);
            work.add(() -> w.write(c.wants, tpal, replaceMode));
        }
        if (!toRemove.isEmpty()) for (Column c : batch) touched.add(c.chunk);
        work.parallelStream().forEach(Runnable::run);
        for (int i = 0; i < writers.size(); i++) {
            ColumnWriter w = writers.get(i);
            w.settle();
            var data = beByChunk.get(MC.chunkKey(MC.chunkX(batch.get(i).chunk.getPos()), MC.chunkZ(batch.get(i).chunk.getPos())));
            if (data != null) for (BlockPos p : data) w.data(p, wantedAt(p), worldBE.get(p.asLong()), replaceMode == 1);
            w.finish();
            placed += w.count();
        }
    }

    private BlockState wantedAt(BlockPos p) {
        int[] src = new int[2];
        pl.inverse(p.getX() - tmin.getX(), p.getZ() - tmin.getZ(), src);
        return tpal[pl.clip.get(src[0], p.getY() - tmin.getY(), src[1])];
    }

    private void spawnDirect(CompoundTag tag) {
        try {
            UUID id = UUID.randomUUID();
            CompoundTag t = tag.copy();
            t.put("UUID", uuidTag(id));
            Entity e = Ents.load(t, serverLevel);
            if (e != null && serverLevel.tryAddFreshEntityWithPassengers(e)) undoRecord.spawned.add(e.getUUID());
        } catch (Throwable t) {
            Nightmatica.LOG.warn("Could not spawn entity: {}", t.toString());
        }
    }

    // ------------------------------------------------------------------ commands (servers)

    private boolean chunkLoaded(int cx, int cz) {
        LevelChunk c = clientLevel.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
        return c != null && !c.isEmpty();
    }

    private boolean cellLoaded(int i) {
        int x0 = Math.max(tmin.getX(), cellX[i] * cell), x1 = Math.min(tmax.getX(), cellX[i] * cell + cell - 1);
        int z0 = Math.max(tmin.getZ(), cellZ[i] * cell), z1 = Math.min(tmax.getZ(), cellZ[i] * cell + cell - 1);
        for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) if (!chunkLoaded(cx, cz)) return false;
        return true;
    }

    private void tickCommands(long deadline) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.getConnection() == null) { cancel(); return; }
        NmConfig cfg = NmConfig.get();
        // 1) send queued commands within the rate limits
        int sent = 0;
        long cost = 0;
        long maxCost = cfg.commandsPerTick * 4096L;
        while (!queue.isEmpty() && sent < cfg.commandsPerTick && cost < maxCost) {
            Queued q = queue.poll();
            if (Cmd.send(q.cmd())) { commands++; placed += q.cost(); }
            sent++;
            cost += q.cost();
        }
        // 2) generate more commands from loaded cells while the queue is short
        if (phase == 0) {
            boolean progressed = false;
            while (queue.size() < 4000 && cellsLeft > 0 && System.nanoTime() < deadline) {
                int best = pickLoadedCell(mc);
                if (best < 0) break;
                int cx = cellX[best], cy = cellY[best], cz = cellZ[best];
                cellsLeft--;
                cellX[best] = cellX[cellsLeft]; cellY[best] = cellY[cellsLeft]; cellZ[best] = cellZ[cellsLeft];
                processCell(cx, cy, cz, clientLevel);
                cellsDone++;
                progressed = true;
            }
            if (cellsLeft == 0) phase = 1;
            else if (!progressed && queue.isEmpty()) {
                state = State.WAITING;
                detail = tour != null ? tour.step(pendingChunkKeys(), pendingChunkCount, k -> chunkLoaded((int) k, (int) (k >> 32)))
                        : Fmt.num(cellsLeft) + " cells wait for their chunks - go near them (or enable Paste Auto-Tour)";
            } else {
                state = State.RUNNING;
                detail = Fmt.num(placed) + " blocks · " + Fmt.num(commands) + " commands · " + queue.size() + " queued";
            }
        }
        if (phase == 1) {
            stage = "Summoning entities";
            int guard = 0;
            boolean waiting = false;
            while (entityIndex < worldEntities.size() && queue.size() < 200 && guard++ < 50) {
                CompoundTag t = worldEntities.get(entityIndex);
                ListTag pos = Nbts.getListOrEmpty(t, "Pos");
                int ex = (int) Math.floor(Nbts.getDoubleOr(pos, 0, 0)), ez = (int) Math.floor(Nbts.getDoubleOr(pos, 2, 0));
                if (!chunkLoaded(ex >> 4, ez >> 4)) { waiting = true; break; }
                queueSummon(t);
                entityIndex++;
            }
            if (waiting && queue.isEmpty()) {
                state = State.WAITING;
                detail = "Entities wait for their chunks - go near them";
            }
            if (entityIndex >= worldEntities.size()) phase = 2;
        }
        if (phase == 2 && queue.isEmpty() && inWorkers.get() == 0) complete();
        done = cellsDone;
    }

    private long[] chunkKeys = new long[0];
    private int pendingChunkCount;

    private long[] pendingChunkKeys() {
        it.unimi.dsi.fastutil.longs.LongOpenHashSet set = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        for (int i = 0; i < cellsLeft; i++) {
            int x0 = Math.max(tmin.getX(), cellX[i] * cell), z0 = Math.max(tmin.getZ(), cellZ[i] * cell);
            set.add(MC.chunkKey(x0 >> 4, z0 >> 4));
        }
        chunkKeys = set.toLongArray();
        pendingChunkCount = chunkKeys.length;
        return chunkKeys;
    }

    private int pickLoadedCell(Minecraft mc) {
        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        int best = -1;
        double bestD = Double.MAX_VALUE;
        int checked = 0;
        for (int i = 0; i < cellsLeft; i++) {
            double dx = cellX[i] * cell + cell / 2.0 - px, dy = cellY[i] * cell + cell / 2.0 - py, dz = cellZ[i] * cell + cell / 2.0 - pz;
            double d = dx * dx + dy * dy * 0.25 + dz * dz;
            if (d >= bestD) continue;
            if (++checked > 4096 && best >= 0) break;
            if (!cellLoaded(i)) continue;
            bestD = d;
            best = i;
        }
        return best;
    }

    // ------------------------------------------------------------------ shared cell logic

    /** Turns one cell into commands. */
    private void processCell(int cx, int cy, int cz, Level level) {
        int x0 = Math.max(tmin.getX(), cx * cell), x1 = Math.min(tmax.getX(), cx * cell + cell - 1);
        int y0 = Math.max(Math.max(tmin.getY(), MC.minY(level)), cy * cell), y1 = Math.min(tmax.getY(), cy * cell + cell - 1);
        int z0 = Math.max(tmin.getZ(), cz * cell), z1 = Math.min(tmax.getZ(), cz * cell + cell - 1);
        if (x0 > x1 || y0 > y1 || z0 > z1) return;
        captureUndo(level, x0, y0, z0, x1, y1, z1);

        int n = cell;
        int[] buf = new int[n * n * n];
        java.util.Arrays.fill(buf, -1);
        List<long[]> beHere = new ArrayList<>();
        BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
        int[] src = new int[2];
        Clip clip = pl.clip;
        int ox = tmin.getX(), oy = tmin.getY(), oz = tmin.getZ();
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                pl.inverse(x - ox, z - oz, src);
                int sx = src[0], sz = src[1];
                for (int y = y0; y <= y1; y++) {
                    if (onlySections != null) {
                        int si = SectionGrab.clipIndex(clip, tmin, x >> 4, y >> 4, z >> 4);
                        if (si < 0 || !onlySections[si]) continue;
                    }
                    int id = clip.get(sx, y - oy, sz);
                    long wkey = BlockPos.asLong(x, y, z);
                    CompoundTag be = pasteBE && hasBEBlock[id] ? worldBE.get(wkey) : null;
                    if (!want(id, level, mp.set(x, y, z), be != null)) continue;
                    if (be != null) {
                        beHere.add(new long[]{wkey, id});
                    } else {
                        buf[((y - cy * n) * n + (z - cz * n)) * n + (x - cx * n)] = id;
                    }
                }
            }
        }
        long limit = mode == Mode.WORLDEDIT ? Long.MAX_VALUE : 32768;
        int bx = cx * n, by = cy * n, bz = cz * n;
        Greedy.merge(buf, n, limit, (id, ax, ay, az, ex, ey, ez) -> {
            String s = stateStr(id);
            int vol = (ex - ax + 1) * (ey - ay + 1) * (ez - az + 1);
            int X0 = bx + ax, Y0 = by + ay, Z0 = bz + az, X1 = bx + ex, Y1 = by + ey, Z1 = bz + ez;
            if (vol == 1) {
                queue.add(new Queued("setblock " + X0 + " " + Y0 + " " + Z0 + " " + s + MC.strict(), 1));
            } else if (vol <= 32768) {
                queue.add(new Queued("fill " + X0 + " " + Y0 + " " + Z0 + " " + X1 + " " + Y1 + " " + Z1 + " " + s + MC.strict(), vol));
            } else {
                queue.add(new Queued("/pos1 " + X0 + "," + Y0 + "," + Z0, 0));
                queue.add(new Queued("/pos2 " + X1 + "," + Y1 + "," + Z1, 0));
                queue.add(new Queued("/set " + s, Math.min(vol, 4096 * 8)));
            }
        });
        for (long[] e : beHere) {
            BlockPos p = BlockPos.of(e[0]);
            CompoundTag data = worldBE.get(e[0]).copy();
            data.remove("id"); data.remove("x"); data.remove("y"); data.remove("z");
            String cmd = "setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " " + stateStr((int) e[1]) + data + MC.strict();
            if (cmd.length() > Cmd.MAX_LENGTH) {
                skippedLong++;
                cmd = "setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " " + stateStr((int) e[1]) + MC.strict();
            }
            queue.add(new Queued(cmd, 1));
        }
    }

    private String stateStr(int id) {
        String s = stateStr[id];
        if (s == null) stateStr[id] = s = StateCodec.serialize(tpal[id]);
        return s;
    }

    private boolean want(int id, Level level, BlockPos p, boolean hasBE) {
        if (leave[id]) return false;
        if (replaceMode != 0 || (skipIdentical && !hasBE)) {
            BlockState cur = level.getBlockState(p);
            if (replaceMode == 1 && !cur.isAir()) return false;
            if (replaceMode == 2 && cur.isAir()) return false;
            if (skipIdentical && !hasBE && cur == tpal[id]) return false;
        }
        return true;
    }

    private void queueSummon(CompoundTag world) {
        CompoundTag t = world.copy();
        String id = Nbts.getStringOr(t, "id", "");
        if (id.isEmpty()) return;
        ListTag pos = Nbts.getListOrEmpty(t, "Pos");
        double x = Nbts.getDoubleOr(pos, 0, 0), y = Nbts.getDoubleOr(pos, 1, 0), z = Nbts.getDoubleOr(pos, 2, 0);
        t.remove("id"); t.remove("Pos"); t.remove("Motion");
        UUID u = UUID.randomUUID();
        t.put("UUID", uuidTag(u));
        undoRecord.spawned.add(u);
        String cmd = String.format(Locale.ROOT, "summon %s %.4f %.4f %.4f %s", id, x, y, z, t);
        if (cmd.length() > Cmd.MAX_LENGTH) { skippedLong++; return; }
        queue.add(new Queued(cmd, 1));
    }

    private static IntArrayTag uuidTag(UUID u) {
        long m = u.getMostSignificantBits(), l = u.getLeastSignificantBits();
        return new IntArrayTag(new int[]{(int) (m >> 32), (int) m, (int) (l >> 32), (int) l});
    }

    private void removeEntities(List<UUID> ids) {
        if (ids.isEmpty()) return;
        for (UUID u : ids) queue.add(new Queued("kill " + u, 1));
    }

    /** Copies the blocks a cell is about to overwrite (whole world sections) into the undo clip. */
    private void captureUndo(Level level, int x0, int y0, int z0, int x1, int y1, int z1) {
        for (int sx = x0 >> 4; sx <= x1 >> 4; sx++) {
            for (int sz = z0 >> 4; sz <= z1 >> 4; sz++) {
                LevelChunk ch = level instanceof ServerLevel s ? (LevelChunk) s.getChunk(sx, sz, ChunkStatus.FULL, true)
                        : clientLevel.getChunkSource().getChunk(sx, sz, ChunkStatus.FULL, false);
                if (ch == null) continue;
                for (int sy = y0 >> 4; sy <= y1 >> 4; sy++) {
                    int ci = SectionGrab.clipIndex(undo, tmin, sx, sy, sz);
                    if (ci < 0 || undoDone[ci]) continue;
                    undoDone[ci] = true;
                    int idx = level.getSectionIndexFromSectionY(sy);
                    if (idx < 0 || idx >= ch.getSections().length) continue;
                    LevelChunkSection sec = ch.getSections()[idx];
                    if (sec == null || sec.hasOnlyAir()) continue;
                    var copy = sec.getStates().copy();
                    int wx = sx << 4, wy = sy << 4, wz = sz << 4;
                    inWorkers.incrementAndGet();
                    Nightmatica.pool().execute(() -> {
                        try { undo.sections[ci] = SectionGrab.convert(copy, wx, wy, wz, tmin, tmax, undo.palette); }
                        finally { inWorkers.decrementAndGet(); }
                    });
                    for (BlockEntity be : ch.getBlockEntities().values()) {
                        BlockPos p = be.getBlockPos();
                        if ((p.getY() >> 4) != sy || p.getX() < tmin.getX() || p.getY() < tmin.getY() || p.getZ() < tmin.getZ()
                                || p.getX() > tmax.getX() || p.getY() > tmax.getY() || p.getZ() > tmax.getZ()) continue;
                        try {
                            CompoundTag t = EntityGrab.blockEntity(be, level);
                            if (!(level instanceof ServerLevel)) ContainerMemory.merge(dim, p, t);
                            undo.blockEntities.put(Clip.key(p.getX() - tmin.getX(), p.getY() - tmin.getY(), p.getZ() - tmin.getZ()), t);
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }
    }

    private void complete() {
        if (finished()) return;
        if (commandJobCounted) { COMMAND_JOBS.decrementAndGet(); commandJobCounted = false; }
        if (tour != null) tour.finish(NmConfig.get().tourReturn);
        if (!isUndo) UndoStack.push(undoRecord);
        String how = mode == Mode.DIRECT ? "" : " with " + Fmt.num(commands) + " commands";
        String msg = (isUndo ? "Undo finished: " : "Pasted ") + Fmt.num(placed) + " blocks" + how + " in " + Fmt.duration(elapsedMs())
                + (skippedLong > 0 ? " (" + skippedLong + " block entities/entities too large for a command were placed without NBT)" : "");
        finish(State.DONE, msg);
        Nightmatica.good(msg);
    }

    @Override
    protected void onFail() { stopped("failed"); }

    @Override
    protected void onCancel() { stopped("cancelled"); }

    private void stopped(String how) {
        if (commandJobCounted) { COMMAND_JOBS.decrementAndGet(); commandJobCounted = false; }
        queue.clear();
        if (tour != null) tour.finish(NmConfig.get().tourReturn);
        if (!isUndo && cellsDone > 0) {
            UndoStack.push(undoRecord);
            Nightmatica.warn("Paste " + how + " after " + Fmt.num(placed) + " blocks. /nightmatica undo restores what was changed.");
        }
    }

    // ------------------------------------------------------------------ undo

    public static PasteJob undoJob(UndoStack.Record r) {
        Placement p = new Placement(r.before, null, r.min);
        Mode m = autoMode();
        PasteJob j = new PasteJob(p, m, true, r.spawned);
        j.onlySections = r.captured;
        return j;
    }
}
