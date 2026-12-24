package dev.nightmatica.dev;

import com.mojang.blaze3d.pipeline.RenderTarget;
import dev.nightmatica.NmConfig;
import dev.nightmatica.capture.CaptureJob;
import dev.nightmatica.compat.Chunks;
import dev.nightmatica.compat.MC;
import dev.nightmatica.gui.NightScreen;
import dev.nightmatica.io.Formats;
import dev.nightmatica.job.Job;
import dev.nightmatica.job.JobManager;
import dev.nightmatica.paste.PasteJob;
import dev.nightmatica.paste.Placement;
import dev.nightmatica.paste.UndoStack;
import dev.nightmatica.schematic.Clip;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Developer-only scripted run (-Dnightmatica.smoke=true, not part of the released jars): makes a world,
 * saves, pastes, reads back from disk, undoes, compares every block, photographs the menu, writes
 * smoke.txt and closes the game.
 */
public final class SmokeTest {
    private SmokeTest() {}

    private static final int FAR = 4096, N = 16;
    private static int step, wait, idle;
    private static final long began = System.currentTimeMillis();
    private static final List<String> out = new ArrayList<>();
    private static Job job;
    private static CompletableFuture<?> task;
    private static BlockPos min, max, fmin, fmax;
    private static Clip near, before;
    private static NightScreen screen;
    private static int hx = -1, hy = -1, oldAt;
    private static long t0;
    private static int extra;
    private static Placement turned;

    /** Every third row: is the turned schematic in the world as it should be? {@code merged}: its air must have kept the old block. */
    private static void placedRight(ServerLevel level, boolean merged) {
        BlockState[] pal = turned.transformedPalette();
        long bad = 0, checked = 0, kept = 0;
        String first = "";
        for (int x = 0; x < near.sizeX; x++) for (int z = x % 3; z < near.sizeZ; z += 3) {
            BlockPos at = turned.toWorld(x, 0, z);
            for (int y = 0; y < near.sizeY; y++) {
                BlockPos p = at.above(y);
                BlockState want = pal[near.get(x, y, z)], have = level.getBlockState(p);
                if (merged && want.isAir()) {
                    want = before.state(p.getX() - fmin.getX(), y, p.getZ() - fmin.getZ());
                    if (!want.isAir()) kept++;
                }
                checked++;
                if (want != have && !(want.isAir() && have.isAir()) && bad++ == 0) first = p + " want " + want + " have " + have;
            }
        }
        say("  placed right: " + (bad == 0 ? "every block" : bad + " WRONG " + first) + " of " + checked + (merged ? ", " + kept + " old blocks kept" : ""));
    }

    private static void say(String s) {
        out.add(s);
        System.out.println("[smoke] " + s);
        try { Files.write(Path.of("smoke.txt"), out); } catch (Exception ignored) {}
    }

    public static void tick(Minecraft mc) {
        try {
            if (System.currentTimeMillis() - began > 420_000) throw new IllegalStateException("took too long at step " + step);
            if (hx >= 0) mouse(mc);
            if (wait > 0) { wait--; return; }
            if (job != null) {
                if (!job.finished()) return;
                say("  " + job.title + ": " + job.state() + " in " + job.elapsedMs() + " ms - " + job.result());
                if (job.state() != Job.State.DONE) throw new IllegalStateException("job failed");
                job = null;
            }
            if (task != null) {
                if (!task.isDone()) return;
                task.join();
                task = null;
            }
            run(mc);
        } catch (Throwable t) {
            java.io.StringWriter w = new java.io.StringWriter();
            t.printStackTrace(new java.io.PrintWriter(w));
            say("FAILED at step " + step + ": " + w);
            Runtime.getRuntime().halt(1);
        }
    }

    private static void run(Minecraft mc) throws Exception {
        ServerLevel level = mc.getSingleplayerServer() == null || mc.level == null ? null : mc.getSingleplayerServer().getLevel(mc.level.dimension());
        if (Boolean.getBoolean("nightmatica.gallery") && step >= 3) { gallery(mc, level); return; }
        switch (step) {
            case 0 -> {
                if (!(MC.screen() instanceof TitleScreen)) return;
                say("Minecraft " + MC.version());
                for (Method m : CreateWorldScreen.class.getMethods()) if (m.getName().equals("openFresh") && m.getParameterCount() == 2) {
                    m.invoke(null, mc, m.getParameterTypes()[1] == Runnable.class ? (Runnable) () -> {} : null);
                    break;
                }
                step++;
            }
            case 1 -> {
                if (!(MC.screen() instanceof CreateWorldScreen s)) return;
                var ui = s.getUiState();
                ui.setName("smoke");
                ui.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE);
                ui.setSeed("nightmatica");
                Method m = CreateWorldScreen.class.getDeclaredMethod("onCreate");
                m.setAccessible(true);
                m.invoke(s);
                step++;
            }
            case 2 -> {
                if (level == null || mc.player == null || ++idle < 120) return;
                int cx = (mc.player.getBlockX() >> 4) - N / 2, cz = (mc.player.getBlockZ() >> 4) - N / 2;
                // one block off the chunk grid on every side, so partly covered sections are tested too
                min = new BlockPos((cx << 4) + 1, MC.minY(level), (cz << 4) + 1);
                max = new BlockPos((cx + N << 4) - 2, 199, (cz + N << 4) - 2);
                fmin = min.offset(FAR, 0, 0);
                fmax = max.offset(FAR, 0, 0);
                NmConfig c = NmConfig.get();
                c.pasteAir = true; c.pasteEntities = true; c.pasteBlockEntities = true; c.includeEntities = true; c.music = false;
                task = on(level, () -> {
                    var srv = level.getServer();
                    var src = srv.createCommandSourceStack();
                    BlockPos p = mc.player.blockPosition();
                    String at = p.getX() + 3 + " 180 " + p.getZ();
                    for (String cmd : new String[]{"tick freeze",
                            "setblock " + at + " chest[facing=east]{Items:[{Slot:0b,id:\"minecraft:diamond\",count:7}]}",
                            "setblock " + (p.getX() + 4) + " 180 " + p.getZ() + " glowstone",
                            "setblock " + (p.getX() + 5) + " 180 " + p.getZ() + " stone",
                            "summon armor_stand " + at.replace("180", "182") + " {NoGravity:1b}",
                            "summon item_frame " + (p.getX() + 6) + " 180 " + p.getZ() + " {Facing:5b,Item:{id:\"minecraft:emerald\",count:1}}",
                            "summon cow " + at.replace("180", "182") + " {NoGravity:1b,NoAI:1b}"})
                        srv.getCommands().performPrefixedCommand(src, cmd);
                });
                wait = 20;
                step++;
            }
            case 3 -> { say("Save near (mostly loaded)"); save("near", min, max, c -> near = c); step++; }
            case 4 -> { say("Save far, never generated"); save("before", fmin, fmax, c -> before = c); step++; }
            case 5 -> {
                say("Paste near -> far (" + near.volume() + " blocks, " + near.blockEntities.size() + " block entities, " + near.entities.size() + " entities)");
                job = JobManager.start(new PasteJob(new Placement(near, null, fmin), PasteJob.Mode.DIRECT, false, null));
                step++;
                wait = 1;
            }
            case 6 -> { wait = 60; step++; }
            case 7 -> { task = on(level, () -> compareWorld(level)); wait = 80; step++; }
            case 8 -> {
                // light that differs: have the game recompute both sides and see which one was wrong
                int orig = 0, pasted = 0;
                var sky = level.getChunkSource().getLightEngine().getLayerListener(LightLayer.SKY);
                for (int[] d : diffs) {
                    if (sky.getLightValue(new BlockPos(d[0], d[1], d[2])) != d[3]) pasted++;
                    if (sky.getLightValue(new BlockPos(d[0] - FAR, d[1], d[2])) != d[4]) orig++;
                }
                if (!diffs.isEmpty()) say("  after recomputing: pasted side changed " + pasted + ", original side changed " + orig + " of " + diffs.size());
                step++;
            }
            case 9 -> {
                say("Waiting for the far chunks to unload");
                task = on(level, () -> cmd(level, "tick unfreeze"));
                t0 = System.currentTimeMillis();
                step++;
            }
            case 10 -> {
                int n = loaded(level);
                if (n > 0 && System.currentTimeMillis() - t0 < 60_000) { wait = 10; return; }
                say("Save far from disk (" + n + " chunks still loaded)");
                save("disk", fmin, fmax, c -> {
                    compare("disk vs pasted", c, near);
                    say("  block entities " + c.blockEntities.size() + "/" + near.blockEntities.size() + ", entities " + c.entities.size() + "/" + near.entities.size());
                    if (!near.entities.isEmpty() && !c.entities.isEmpty()) say("  entity " + c.entities.get(0).toString().replaceAll("(.{160}).*", "$1"));
                    say("  kinds near " + kinds(near) + " disk " + kinds(c));
                    say("  chest: " + c.blockEntities.values().stream().map(Object::toString).filter(s -> s.contains("diamond")).findFirst().orElse("MISSING"));
                });
                step++;
            }
            case 11 -> {
                if (oldAt == 0) { t0 = System.currentTimeMillis(); say("Same area the V5 way (" + loaded(level) + " loaded at start)"); }
                if (oldAt < N * N) {
                    task = on(level, () -> {
                        long end = System.nanoTime() + 10_000_000L;
                        while (oldAt < N * N && System.nanoTime() < end) {
                            int i = oldAt++;
                            level.getChunk((fmin.getX() >> 4) + i % N, (fmin.getZ() >> 4) + i / N, ChunkStatus.FULL, true);
                        }
                    });
                    return;
                }
                say("  reading alone took " + (System.currentTimeMillis() - t0) + " ms");
                step++;
            }
            case 12 -> {
                say("Undo");
                job = JobManager.start(PasteJob.undoJob(UndoStack.pop()));
                step++;
            }
            case 13 -> { save("undone", fmin, fmax, c -> compare("undone vs before", c, before)); step++; }
            case 14 -> {
                NmConfig c = NmConfig.get();
                switch (extra++) {
                    case 0 -> {
                        turned = new Placement(near, null, fmin);
                        turned.rotation = net.minecraft.world.level.block.Rotation.CLOCKWISE_90;
                        turned.mirror = net.minecraft.world.level.block.Mirror.LEFT_RIGHT;
                        say("Paste turned and mirrored");
                        job = JobManager.start(new PasteJob(turned, PasteJob.Mode.DIRECT, false, null));
                    }
                    case 1 -> task = on(level, () -> placedRight(level, false));
                    case 2 -> job = JobManager.start(PasteJob.undoJob(UndoStack.pop()));
                    case 3 -> {
                        say("Paste merged (replace everything off, air off)");
                        c.fullReplace = false; c.pasteAir = false;
                        job = JobManager.start(new PasteJob(turned, PasteJob.Mode.DIRECT, false, null));
                    }
                    case 4 -> { c.fullReplace = true; c.pasteAir = true; task = on(level, () -> placedRight(level, true)); }
                    case 5 -> { say("Paste the same again"); job = JobManager.start(new PasteJob(turned, PasteJob.Mode.DIRECT, false, null)); }
                    case 6 -> { UndoStack.pop(); job = JobManager.start(new PasteJob(turned, PasteJob.Mode.DIRECT, false, null)); }
                    default -> { UndoStack.pop(); job = JobManager.start(PasteJob.undoJob(UndoStack.pop())); step++; }
                }
            }
            case 15 -> { save("undone2", fmin, fmax, c -> compare("undone again vs before", c, before)); step++; }
            case 16 -> { screen = new NightScreen(null); MC.setScreen(screen); wait = 30; step++; }
            case 17 -> { shot(mc); wait = 3; step++; }
            case 18 -> { page("LIBRARY"); wait = 60; step++; }
            case 19 -> { hover(0.42, 0.40); wait = 7; step++; }
            case 20, 21, 22 -> { shot(mc); wait = 3; step++; }
            case 23 -> { hover(0.42, 0.05); wait = 12; step++; }
            case 24 -> { shot(mc); page("SAVE"); wait = 30; step++; }
            case 25 -> { shot(mc); page("SETTINGS"); wait = 30; step++; }
            case 26 -> { shot(mc); wait = 20; step++; }
            case 27 -> {
                page("LIBRARY");
                Field f = NightScreen.class.getDeclaredField("selected");
                f.setAccessible(true);
                f.set(screen, dev.nightmatica.Library.scanCached(dev.nightmatica.Library.Source.NIGHTMATICA).stream().filter(e -> e.name().startsWith("near")).findFirst().orElse(null));
                wait = 160;
                step++;
            }
            case 28 -> {
                shot(mc);
                BlockPos p = mc.player.blockPosition();
                dev.nightmatica.selection.Selection.set1(p.offset(4, -2, 4), false);
                dev.nightmatica.selection.Selection.set2(p.offset(12, 4, 14), false);
                mc.player.setYRot(-45);
                mc.player.setXRot(15);
                wait = 10;
                step++;
            }
            case 29 -> {
                switch (extra++) {
                    case 8 -> { dev.nightmatica.Actions.placement = turned; page("PLACEMENT"); wait = 30; }
                    case 9 -> { shot(mc); NmConfig.get().fullReplace = false; page("HOME"); page("PLACEMENT"); wait = 30; }
                    default -> { shot(mc); NmConfig.get().fullReplace = true; dev.nightmatica.Actions.placement = null; step++; }
                }
            }
            case 30 -> { MC.setScreen(null); wait = 30; step++; }
            case 31 -> { shot(mc); wait = 20; step++; }
            case 32 -> { say("FINISHED"); step++; mc.stop(); }
            default -> {}
        }
    }

    /** Clean pictures of the menu for the README: gradlew :mc1.21.11:runClient -Dnm.smoke=1 -Dnm.gallery=1 */
    private static void gallery(Minecraft mc, ServerLevel level) throws Exception {
        var files = dev.nightmatica.Library.scanCached(dev.nightmatica.Library.Source.NIGHTMATICA);
        var pick = files.stream().filter(e -> e.name().startsWith("Island")).findFirst().orElse(null);
        Field sel = NightScreen.class.getDeclaredField("selected");
        sel.setAccessible(true);
        switch (step++) {
            case 3 -> {
                on(level, () -> { cmd(level, "time set 4000"); cmd(level, "weather clear"); cmd(level, "gamerule doMobSpawning false");
                    cmd(level, "execute as @p at @s run tp @s ~ 110 ~ -45 38"); cmd(level, "clear @a"); cmd(level, "give @p stick"); });
                mc.player.getAbilities().flying = true;
                mc.player.onUpdateAbilities();
                wait = 80;
            }
            case 4 -> {
                BlockPos p = mc.player.blockPosition();
                BlockPos c = p.offset(36, 0, 36);
                dev.nightmatica.selection.Selection.set1(new BlockPos(c.getX() - 16, 62, c.getZ() - 16), false);
                dev.nightmatica.selection.Selection.set2(new BlockPos(c.getX() + 16, 86, c.getZ() + 16), false);
                wait = 60;
            }
            case 5 -> {
                shot(mc);
                wait = 10;
                if (System.getenv("NM_WORLD") != null) {
                    dev.nightmatica.Actions.load(pick.path(), false);
                    step = 21;
                    NmConfig.get().layerMode = 0;
                    wait = 40;
                }
            }
            case 6 -> { screen = new NightScreen(null); MC.setScreen(screen); wait = 50; }
            case 7 -> { shot(mc); page("LIBRARY"); wait = 60; }
            case 8 -> { hover(0.45, 0.45); wait = 15; }
            case 9 -> { shot(mc); hx = -1; sel.set(screen, pick); wait = 110; }
            case 10 -> { shot(mc); sel.set(screen, null); page("SAVE"); wait = 25; }
            case 11 -> { shot(mc); dev.nightmatica.selection.Areas.save("Smoke area"); page("SELECTION"); wait = 25; }
            case 12 -> { shot(mc); if (pick != null) dev.nightmatica.Actions.load(pick.path(), false); wait = 30; }
            case 13 -> {
                var pl = dev.nightmatica.Actions.placement;
                if (pl == null) throw new IllegalStateException("nothing loaded");
                Clip c = pl.clip;
                long[] h = c.histogram();
                int top = -1;
                for (int i = 0; i < h.length; i++) if (!c.palette.get(i).isAir() && (top < 0 || h[i] > h[top])) top = i;
                var from = c.palette.get(top).getBlock();
                long want = 0, got = 0, other = 0;
                for (int i = 0; i < h.length; i++) if (c.palette.get(i).getBlock() == from) want += h[i];
                dev.nightmatica.Actions.swap(from, net.minecraft.world.level.block.Blocks.DIAMOND_BLOCK);
                Clip d = dev.nightmatica.Actions.placement.clip;
                for (int y = 0; y < c.sizeY; y++) for (int z = 0; z < c.sizeZ; z++) for (int x = 0; x < c.sizeX; x++) {
                    BlockState p = c.state(x, y, z), q = d.state(x, y, z);
                    if (p.getBlock() == from) { if (q.is(net.minecraft.world.level.block.Blocks.DIAMOND_BLOCK)) got++; } else if (p != q) other++;
                }
                say("swap " + from + ": " + got + " of " + want + " swapped, " + other + " others changed");
                dev.nightmatica.Actions.saveCopy();
                invoke("loadMaterials"); page("TOOLS"); wait = 40;
            }
            case 14 -> {
                shot(mc);
                Path saved = dev.nightmatica.Actions.placement.file;
                Clip back = Formats.read(saved, dev.nightmatica.io.Progress.NONE, dev.nightmatica.Nightmatica.pool(), 4);
                compare("saved copy " + saved.getFileName(), back, dev.nightmatica.Actions.placement.clip);
                Files.delete(saved);
                Field f = NightScreen.class.getDeclaredField("scrollTarget"); f.setAccessible(true); f.setFloat(screen, 200); wait = 25;
            }
            case 15 -> { shot(mc); page("PLACEMENT"); wait = 25; }
            case 16 -> { shot(mc); page("APPEARANCE"); wait = 25; }
            case 17 -> { shot(mc); page("SETTINGS"); wait = 10; invoke("openQuick"); wait = 25; }
            case 18 -> {
                shot(mc);
                Field f = NightScreen.class.getDeclaredField("modal"); f.setAccessible(true); f.set(screen, null);
                page("LIBRARY"); invoke("openViewer", pick); wait = 80;
            }
            case 19 -> { shot(mc); f("viewer").set(screen, null); invoke("confirmDelete", pick); wait = 25; }
            case 20 -> { shot(mc); f("modal").set(screen, null); invoke("openCardMenu", pick); hover(0.5, 0.6); wait = 25; }
            case 21 -> {
                shot(mc);
                if (screen != null) say(String.format("glass %.2f ms per picture, %d fps", NightScreen.glassMs, mc.getFps()));
                hx = -1;
                mc.player.setYRot(-45); mc.player.setXRot(30);
                var pl = dev.nightmatica.Actions.placement;
                BlockPos p = mc.player.blockPosition();
                pl.origin = p.offset(3, -8, 3);
                MC.setScreen(null); wait = 40;
            }
            case 22 -> { shot(mc); world(mc); say("ghost: " + dev.nightmatica.render.Ghost.status() + ", " + mc.getFps() + " fps"); dev.nightmatica.render.Ghost.moveLayer(1); wait = 30; }
            case 23 -> { shot(mc); say("ghost: " + dev.nightmatica.render.Ghost.status()); NmConfig.get().layerMode = 0; wait = 10; }
            case 24 -> { say("FINISHED"); mc.stop(); }
            default -> {}
        }
    }

    private static Field f(String n) throws Exception { Field f = NightScreen.class.getDeclaredField(n); f.setAccessible(true); return f; }

    private static void invoke(String name, Object... args) throws Exception {
        for (Method m : NightScreen.class.getDeclaredMethods()) if (m.getName().equals(name) && m.getParameterCount() == args.length) { m.setAccessible(true); m.invoke(screen, args); return; }
        throw new NoSuchMethodException(name);
    }

    private static void save(String name, BlockPos a, BlockPos b, Consumer<Clip> then) {
        job = JobManager.start(new CaptureJob(name, a, b, CaptureJob.outputsFor(name, new ArrayList<>(name.equals("near") ? List.of(Formats.Format.values()) : List.of(Formats.Format.NIGHTMATIC, Formats.Format.SCHEM))), then));
    }

    private static CompletableFuture<?> on(ServerLevel level, Runnable r) { return CompletableFuture.runAsync(r, level.getServer()); }

    private static void cmd(ServerLevel level, String s) { level.getServer().getCommands().performPrefixedCommand(level.getServer().createCommandSourceStack(), s); }

    private static int loaded(ServerLevel level) {
        return CompletableFuture.supplyAsync(() -> {
            int n = 0;
            for (int i = 0; i < N * N; i++) if (level.getChunkSource().getChunkNow((fmin.getX() >> 4) + i % N, (fmin.getZ() >> 4) + i / N) != null) n++;
            return n;
        }, level.getServer()).join();
    }

    private static java.util.Map<String, Integer> kinds(Clip c) {
        var m = new java.util.TreeMap<String, Integer>();
        for (var e : c.entities) m.merge(dev.nightmatica.compat.Nbts.getStringOr(e, "id", "?"), 1, Integer::sum);
        return m;
    }

    private static void compare(String what, Clip a, Clip b) {
        long bad = 0;
        String first = "";
        for (int y = 0; y < a.sizeY; y++) for (int z = 0; z < a.sizeZ; z++) for (int x = 0; x < a.sizeX; x++) {
            BlockState p = a.state(x, y, z), q = b.state(x, y, z);
            if (p != q && bad++ < 3) first += " [" + x + "," + y + "," + z + " " + p + " / " + q + "]";
        }
        say("  " + what + ": " + (bad == 0 ? "every block identical" : bad + " DIFFERENT" + first));
    }

    private static final List<int[]> diffs = java.util.Collections.synchronizedList(new ArrayList<>());

    /** Pasted chunks against the clip and, for light and heightmaps, against the original. */
    private static void compareWorld(ServerLevel level) {
        long bad = 0, light = 0, sky = 0, checked = 0, height = 0;
        String first = "", firstLight = "";
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int cz = fmin.getZ() >> 4; cz <= fmax.getZ() >> 4; cz++) for (int cx = fmin.getX() >> 4; cx <= fmax.getX() >> 4; cx++) {
            LevelChunk far = level.getChunk(cx, cz), src = level.getChunk(cx - FAR / 16, cz);
            boolean inner = cx > (fmin.getX() >> 4) + 1 && cx < (fmax.getX() >> 4) - 1 && cz > (fmin.getZ() >> 4) + 1 && cz < (fmax.getZ() >> 4) - 1;
            for (int z = Math.max(fmin.getZ(), cz << 4); z <= Math.min(fmax.getZ(), (cz << 4) + 15); z++)
                for (int x = Math.max(fmin.getX(), cx << 4); x <= Math.min(fmax.getX(), (cx << 4) + 15); x++) {
                    for (Heightmap.Types t : new Heightmap.Types[]{Heightmap.Types.WORLD_SURFACE, Heightmap.Types.MOTION_BLOCKING, Heightmap.Types.OCEAN_FLOOR})
                        if (far.getHeight(t, x, z) != src.getHeight(t, x - FAR, z)) height++;
                    for (int y = fmin.getY(); y <= fmax.getY(); y++) {
                        BlockState want = near.state(x - fmin.getX(), y - fmin.getY(), z - fmin.getZ());
                        BlockState have = far.getBlockState(p.set(x, y, z));
                        if (have != want && bad++ < 3) first += " [" + p.toShortString() + " " + have + " / " + want + "]";
                        if (!inner || (x + y + z) % 5 != 0 || Chunks.solid(have)) continue;
                        checked++;
                        BlockPos q = new BlockPos(x - FAR, y, z);
                        int a = level.getBrightness(LightLayer.BLOCK, p), b = level.getBrightness(LightLayer.BLOCK, q);
                        int c = level.getBrightness(LightLayer.SKY, p), d = level.getBrightness(LightLayer.SKY, q);
                        if (a != b && light++ < 2) firstLight += " [block light " + p.toShortString() + " " + have + " " + a + " / " + b + "]";
                        if (c != d) diffs.add(new int[]{x, y, z, c, d});
                        if (c != d && sky++ < 2) firstLight += " [sky light " + p.toShortString() + " " + have + " " + c + " / " + d + "]";
                    }
                }
        }
        say("  world vs clip: " + (bad == 0 ? "every block identical" : bad + " DIFFERENT" + first));
        for (int[] d : diffs) {
            level.getChunkSource().getLightEngine().checkBlock(new BlockPos(d[0], d[1], d[2]));
            level.getChunkSource().getLightEngine().checkBlock(new BlockPos(d[0] - FAR, d[1], d[2]));
        }
        say("  heightmaps different: " + height + ", light different: " + light + " block, " + sky + " sky of " + checked + " checked" + firstLight);
    }

    // ------------------------------------------------------------------ menu

    private static void page(String name) throws Exception {
        for (Method m : NightScreen.class.getDeclaredMethods()) if (m.getName().equals("go")) {
            m.setAccessible(true);
            for (Object o : m.getParameterTypes()[0].getEnumConstants()) if (((Enum<?>) o).name().equals(name)) m.invoke(screen, o);
        }
    }

    private static void hover(double x, double y) { hx = (int) (x * 1000); hy = (int) (y * 1000); }

    private static void mouse(Minecraft mc) throws Exception {
        for (String n : new String[]{"xpos", "ypos"}) {
            Field f = mc.mouseHandler.getClass().getDeclaredField(n);
            f.setAccessible(true);
            f.setDouble(mc.mouseHandler, n.equals("xpos") ? hx / 1000.0 * mc.getWindow().getScreenWidth() : hy / 1000.0 * mc.getWindow().getScreenHeight());
        }
    }

    private static void world(Minecraft mc) {
        say("player " + mc.player.position() + " yaw " + mc.player.getYRot() + " pitch " + mc.player.getXRot() + ", placement " + dev.nightmatica.Actions.placement.min() + " .. " + dev.nightmatica.Actions.placement.max());
    }

    private static void shot(Minecraft mc) throws Exception {
        RenderTarget rt = null;
        for (Object o : new Object[]{mc, mc.gameRenderer}) for (Method m : o.getClass().getMethods())
            if (rt == null && m.getParameterCount() == 0 && m.getReturnType() == RenderTarget.class && m.getName().toLowerCase().contains("main")) rt = (RenderTarget) m.invoke(o);
        Screenshot.grab(new File("."), rt, (Component c) -> {});
    }
}
