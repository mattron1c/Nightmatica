package dev.nightmatica.capture;

import dev.nightmatica.compat.MC;
import dev.nightmatica.NmConfig;
import dev.nightmatica.Nightmatica;
import dev.nightmatica.io.Formats;
import dev.nightmatica.job.Job;
import dev.nightmatica.schematic.Clip;
import dev.nightmatica.schematic.Preview;
import dev.nightmatica.util.Fmt;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Saves the selection. The area is split into one tiny task per chunk; each tick only as many chunks
 * are grabbed as fit in the time budget, and packing/compression happens on worker threads. All the
 * pieces end up in one clip and one file per chosen format.
 *
 * Singleplayer: see {@link WorldCapture} - loaded chunks from memory, the rest straight from the world folder.
 * Multiplayer: reads the chunks your client has loaded and waits for the rest (fly over them, or
 * turn on Auto-Tour), filling chest contents from Container Memory.
 */
public final class CaptureJob extends Job {
    public record Output(Path path, Formats.Format format) {}

    private final BlockPos min, max;
    private final Clip clip;
    private final List<Output> outputs;
    private final boolean server;
    private final ClientLevel clientLevel;
    private final ServerLevel serverLevel;
    private final String dim;
    private final int entityMode;
    private final boolean blockEntities, memory, waitForChunks;
    private final Consumer<Clip> onCaptured;

    private final long[] pending;
    private volatile int pendingCount;
    private final int totalChunks;
    private final AtomicInteger inWorkers = new AtomicInteger();
    private final IntOpenHashSet seenEntities = new IntOpenHashSet();
    private final AutoTour tour;
    private WorldCapture world;
    private Future<?> writing;
    private volatile boolean writeDone;
    private volatile Throwable writeError;
    private boolean forceFinish;
    private long capturedBlocks;
    private long captureMs;
    private int phase; // 0 capture, 1 drain, 2 write

    public CaptureJob(String name, BlockPos min, BlockPos max, List<Output> outputs, Consumer<Clip> onCaptured) {
        super("Save " + name);
        Minecraft mc = Minecraft.getInstance();
        NmConfig cfg = NmConfig.get();
        this.min = min;
        this.max = max;
        this.outputs = outputs;
        this.onCaptured = onCaptured;
        this.clientLevel = mc.level;
        this.dim = MC.dim(mc.level);
        var integrated = mc.getSingleplayerServer();
        this.serverLevel = integrated == null ? null : integrated.getLevel(mc.level.dimension());
        this.server = serverLevel != null;
        this.entityMode = cfg.includeEntities ? 1 : 0;
        this.blockEntities = cfg.includeBlockEntities;
        this.memory = cfg.containerMemory && !server;
        this.waitForChunks = cfg.waitForChunks;
        this.tour = !server && cfg.autoTour ? new AutoTour() : null;
        this.clip = SectionGrab.alignedClip(min, max);
        clip.meta.name = name;
        clip.meta.author = cfg.author.isEmpty() && mc.player != null ? mc.player.getName().getString() : cfg.author;
        clip.meta.dimension = dim;
        clip.meta.hasOrigin = true;
        clip.meta.originX = min.getX(); clip.meta.originY = min.getY(); clip.meta.originZ = min.getZ();

        int cx0 = min.getX() >> 4, cx1 = max.getX() >> 4, cz0 = min.getZ() >> 4, cz1 = max.getZ() >> 4;
        int n = (cx1 - cx0 + 1) * (cz1 - cz0 + 1);
        pending = new long[n];
        int i = 0;
        for (int cz = cz0; cz <= cz1; cz++) for (int cx = cx0; cx <= cx1; cx++) pending[i++] = MC.chunkKey(cx, cz);
        pendingCount = n;
        totalChunks = n;
        total = n;
        stage = server ? "Reading world (singleplayer)" : "Reading loaded chunks";
    }

    public Clip clip() { return clip; }

    /** Save now, writing chunks that never loaded as air. */
    public void finishNow() { forceFinish = true; }

    /**
     * The player left the world. On a server the chunks already read are kept and written (the rest
     * become air) - losing a half-finished multi-million block capture to a kick would be worse.
     * In singleplayer the integrated server is stopping, so the capture is cancelled.
     */
    public void disconnected() {
        if (finished() || phase != 0) return;
        if (server) { cancel(); return; }
        clip.meta.missingSections = (long) pendingCount * clip.secY;
        if (pendingCount > 0)
            Nightmatica.warn("Disconnected - saving what was captured; " + Fmt.num(pendingCount) + " chunks become air.");
        state = State.RUNNING;
        phase = 1;
    }

    public int missingChunks() { return phase == 0 ? pendingCount : 0; }

    @Override
    public void tick(long deadline) {
        switch (phase) {
            case 0 -> tickCapture(deadline);
            case 1 -> {
                stage = "Packing sections";
                detail = inWorkers.get() + " sections left";
                if (inWorkers.get() == 0) startWrite();
            }
            case 2 -> {
                if (writeError != null) {
                    Throwable t = writeError;
                    if (t instanceof java.util.concurrent.CancellationException) finish(State.CANCELLED, "Cancelled");
                    else {
                        Nightmatica.LOG.error("Save failed", t);
                        finish(State.FAILED, "Error: " + t.getMessage());
                        Nightmatica.bad(title + " failed: " + t.getMessage());
                    }
                } else if (writeDone) {
                    report();
                }
            }
        }
    }

    private void tickCapture(long deadline) {
        long t0 = System.nanoTime();
        if (server) {
            if (world == null) world = new WorldCapture(this, serverLevel, new DiskGrab(clip, min, max, blockEntities, entityMode),
                    entityMode > 0, pending, (ch, entities) -> grabChunk(ch, serverLevel, entities));
            if (world.error != null) throw new RuntimeException(world.error);
            world.tick();
            pendingCount = world.chunksLeft();
            detail = world.preparing() ? "Saving the world first" : world.detail();
        } else {
            int i = 0;
            boolean any = false;
            while (i < pendingCount && System.nanoTime() < deadline) {
                long k = pending[i];
                LevelChunk ch = clientLevel.getChunkSource().getChunk((int) k, (int) (k >> 32), ChunkStatus.FULL, false);
                if (ch != null && !ch.isEmpty()) {
                    grabChunk(ch, clientLevel, entityMode > 0);
                    pending[i] = pending[--pendingCount];
                    any = true;
                } else {
                    i++;
                }
            }
            if (!any && pendingCount > 0) {
                state = State.WAITING;
                if (tour != null) detail = tour.step(pending, pendingCount, key -> {
                    LevelChunk c = clientLevel.getChunkSource().getChunk((int) key, (int) (key >> 32), ChunkStatus.FULL, false);
                    return c != null && !c.isEmpty();
                });
                else detail = Fmt.num(pendingCount) + " chunks not loaded yet - fly over them, enable Auto-Tour, or Save Now";
                if (!waitForChunks) forceFinish = true;
            } else {
                state = State.RUNNING;
                detail = Fmt.num(totalChunks - pendingCount) + " / " + Fmt.num(totalChunks) + " chunks";
            }
        }
        captureMs += (System.nanoTime() - t0) / 1_000_000;
        done = totalChunks - pendingCount;
        if (server ? world.finished() : pendingCount == 0 || forceFinish) {
            clip.meta.missingSections = (long) pendingCount * clip.secY;
            if (pendingCount > 0)
                Nightmatica.warn(Fmt.num(pendingCount) + " chunks were never loaded and are saved as air.");
            if (tour != null) tour.finish(NmConfig.get().tourReturn);
            state = State.RUNNING;
            phase = 1;
        }
    }

    /** Runs on the thread that owns {@code level}. */
    private void grabChunk(LevelChunk ch, Level level, boolean entities) {
        ChunkPos cp = ch.getPos();
        LevelChunkSection[] secs = ch.getSections();
        int sy0 = min.getY() >> 4, sy1 = max.getY() >> 4;
        for (int sy = sy0; sy <= sy1; sy++) {
            int idx = level.getSectionIndexFromSectionY(sy);
            if (idx < 0 || idx >= secs.length) continue;
            LevelChunkSection s = secs[idx];
            if (s == null || s.hasOnlyAir()) continue;
            int ci = SectionGrab.clipIndex(clip, min, MC.chunkX(cp), sy, MC.chunkZ(cp));
            if (ci < 0) continue;
            PalettedContainer<BlockState> copy = s.getStates().copy();
            int wx = MC.chunkX(cp) << 4, wy = sy << 4, wz = MC.chunkZ(cp) << 4;
            inWorkers.incrementAndGet();
            Nightmatica.pool().execute(() -> {
                try {
                    clip.sections[ci] = SectionGrab.convert(copy, wx, wy, wz, min, max, clip.palette);
                } catch (Throwable t) {
                    Nightmatica.LOG.error("Section pack failed", t);
                } finally {
                    inWorkers.decrementAndGet();
                }
            });
        }
        capturedBlocks += (long) (Math.min(max.getX(), (MC.chunkX(cp) << 4) + 15) - Math.max(min.getX(), MC.chunkX(cp) << 4) + 1)
                * (Math.min(max.getZ(), (MC.chunkZ(cp) << 4) + 15) - Math.max(min.getZ(), MC.chunkZ(cp) << 4) + 1) * (max.getY() - min.getY() + 1);

        if (blockEntities) {
            for (BlockEntity be : ch.getBlockEntities().values()) {
                BlockPos p = be.getBlockPos();
                if (!inside(p)) continue;
                try {
                    CompoundTag t = EntityGrab.blockEntity(be, level);
                    if (memory) ContainerMemory.merge(dim, p, t);
                    synchronized (clip.blockEntities) {
                        clip.blockEntities.put(Clip.key(p.getX() - min.getX(), p.getY() - min.getY(), p.getZ() - min.getZ()), t);
                    }
                } catch (Throwable t) {
                    Nightmatica.LOG.warn("Skipping block entity at {}: {}", p, t.toString());
                }
            }
        }
        if (entities) {
            AABB box = new AABB(Math.max(min.getX(), cp.getMinBlockX()), min.getY(), Math.max(min.getZ(), cp.getMinBlockZ()),
                    Math.min(max.getX(), cp.getMaxBlockX()) + 1, max.getY() + 1, Math.min(max.getZ(), cp.getMaxBlockZ()) + 1);
            for (Entity e : level.getEntities((Entity) null, box, e -> EntityGrab.wanted(e, entityMode))) {
                if (e.isPassenger()) continue;
                synchronized (seenEntities) {
                    if (!seenEntities.add(e.getId())) continue;
                }
                try {
                    CompoundTag t = EntityGrab.entity(e, level, min);
                    if (t != null) synchronized (clip.entities) { clip.entities.add(t); }
                } catch (Throwable t) {
                    Nightmatica.LOG.warn("Skipping entity {}: {}", e, t.toString());
                }
            }
        }
    }

    private boolean inside(BlockPos p) {
        return p.getX() >= min.getX() && p.getY() >= min.getY() && p.getZ() >= min.getZ()
                && p.getX() <= max.getX() && p.getY() <= max.getY() && p.getZ() <= max.getZ();
    }

    private void startWrite() {
        phase = 2;
        stage = "Writing files";
        detail = "";
        writing = Nightmatica.io().submit(() -> {
            try {
                begin("Optimizing palette", 1);
                clip.compactPalette();
                begin("Counting blocks", 1);
                clip.meta.nonAir = clip.countNonAir();
                begin("Drawing preview", 1);
                Preview.compute(clip, 128);
                NmConfig cfg = NmConfig.get();
                List<Output> todo = new ArrayList<>();
                for (Output o : outputs) {
                    if (o.format() != Formats.Format.NIGHTMATIC && clip.volume() > Integer.MAX_VALUE - 64) {
                        Nightmatica.warn("Skipped " + o.format().ext + ": " + Fmt.num(clip.volume()) + " blocks is more than that format can hold. The .nightmatic copy has everything.");
                        continue;
                    }
                    todo.add(o);
                }
                if (todo.isEmpty()) {
                    // never end up with nothing on disk
                    Output fallback = outputsFor(clip.meta.name, List.of(Formats.Format.NIGHTMATIC)).get(0);
                    todo.add(fallback);
                    outputs.add(fallback);
                }
                outputs.removeIf(o -> !todo.contains(o));
                if (cfg.parallelWrites && todo.size() > 1) {
                    // Each format writes on its own thread; compression inside each still uses the shared pool.
                    stage = "Writing " + todo.size() + " files at once";
                    List<java.util.concurrent.CompletableFuture<Void>> fs = new ArrayList<>();
                    for (Output o : todo) {
                        fs.add(java.util.concurrent.CompletableFuture.runAsync(() -> {
                            try {
                                Formats.write(clip, o.path(), o.format(), new dev.nightmatica.io.Progress() {
                                    @Override public void begin(String s, long t) { checkCancel(); }
                                    @Override public void stage(String s) { checkCancel(); }
                                    @Override public void set(long d) { checkCancel(); }
                                    @Override public boolean cancelled() { return CaptureJob.this.cancelled(); }
                                }, Nightmatica.pool(), cfg.compressionLevel(o.format() == Formats.Format.NIGHTMATIC), cfg.threads());
                            } catch (java.io.IOException e) {
                                throw new java.io.UncheckedIOException(e);
                            }
                        }, r -> { Thread t = new Thread(r, "Nightmatica-write-" + o.format().id); t.setDaemon(true); t.start(); }));
                    }
                    begin("Writing " + todo.size() + " files at once", todo.size());
                    for (var f : fs) {
                        try {
                            f.join();
                        } catch (java.util.concurrent.CompletionException ce) {
                            Throwable c = ce.getCause();
                            if (c instanceof java.io.UncheckedIOException u) throw u.getCause();
                            if (c instanceof RuntimeException re) throw re;
                            throw new RuntimeException(c);
                        }
                        set(done + 1);
                    }
                } else {
                    for (Output o : todo) {
                        Formats.write(clip, o.path(), o.format(), this, Nightmatica.pool(), cfg.compressionLevel(o.format() == Formats.Format.NIGHTMATIC), cfg.threads());
                    }
                }
                writeDone = true;
            } catch (Throwable t) {
                writeError = t;
            }
        });
    }

    private void report() {
        StringBuilder sb = new StringBuilder();
        for (Output o : outputs) {
            long size = 0;
            try { size = Files.size(o.path()); } catch (Exception ignored) {}
            if (!sb.isEmpty()) sb.append(", ");
            sb.append(o.path().getFileName()).append(" (").append(Fmt.bytes(size)).append(")");
        }
        String msg = "Saved " + Fmt.num(clip.volume()) + " blocks (" + Fmt.num(clip.meta.nonAir) + " non-air, "
                + clip.blockEntities.size() + " block entities, " + clip.entities.size() + " entities) in " + Fmt.duration(elapsedMs()) + " → " + sb;
        finish(State.DONE, msg);
        Nightmatica.good(msg);
        if (onCaptured != null) onCaptured.accept(clip);
    }

    @Override
    protected void onCancel() {
        if (writing != null) writing.cancel(false);
        if (tour != null) tour.finish(NmConfig.get().tourReturn);
        for (Output o : outputs) {
            try { Files.deleteIfExists(o.path().resolveSibling(o.path().getFileName() + ".part")); } catch (Exception ignored) {}
        }
    }

    /** Names a set of outputs that do not overwrite anything ("name", "name (2)", ...). */
    public static List<Output> outputsFor(String name, List<Formats.Format> formats) {
        Path dir = Nightmatica.schematicsDir();
        String base = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (base.isEmpty()) base = "schematic";
        String chosen = base;
        for (int n = 2; ; n++) {
            boolean clash = false;
            for (Formats.Format f : formats) if (Files.exists(dir.resolve(chosen + f.ext))) clash = true;
            if (!clash) break;
            chosen = base + " (" + n + ")";
        }
        List<Output> l = new ArrayList<>();
        for (Formats.Format f : formats) l.add(new Output(dir.resolve(chosen + f.ext), f));
        return l;
    }
}
