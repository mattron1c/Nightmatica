package dev.nightmatica.dev;

import dev.nightmatica.compat.Nbts;
import dev.nightmatica.io.Formats;
import dev.nightmatica.io.Progress;
import dev.nightmatica.schematic.BlockPalette;
import dev.nightmatica.schematic.Clip;
import dev.nightmatica.schematic.Section;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Offline round-trip test (gradlew formatTest): writes a clip in every format, reads it back and
 * compares every block, then times a 100M-block save. Never starts the game.
 */
public final class FormatSelfTest {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        int threads = Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
        ExecutorService pool = Executors.newFixedThreadPool(threads, r -> { Thread t = new Thread(r); t.setDaemon(true); return t; });
        Path dir = Files.createTempDirectory("nmtest");
        boolean ok = true;

        BlockState[] states = {
                Blocks.AIR.defaultBlockState(), Blocks.STONE.defaultBlockState(), Blocks.WATER.defaultBlockState(),
                Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST).setValue(BlockStateProperties.WATERLOGGED, true),
                Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.WATERLOGGED, true),
                Blocks.CHEST.defaultBlockState(), Blocks.KELP.defaultBlockState(), Blocks.SEAGRASS.defaultBlockState(),
                Blocks.GLASS.defaultBlockState(), Blocks.REDSTONE_WIRE.defaultBlockState()
        };
        // Small clip with an unaligned grid offset, random blocks, uniform sections, a block entity and an entity.
        BlockPalette pal = new BlockPalette();
        int[] ids = new int[states.length];
        for (int i = 0; i < states.length; i++) ids[i] = pal.idOf(states[i]);
        Clip c = new Clip(70, 40, 50, 5, 3, 9, pal);
        Random r = new Random(42);
        int[] scratch = Section.newScratch();
        char[] buf = new char[4096];
        for (int sy = 0; sy < c.secY; sy++) for (int sz = 0; sz < c.secZ; sz++) for (int sx = 0; sx < c.secX; sx++) {
            if (sy == 0) { c.setSection(sx, sy, sz, Section.uniform(ids[1])); continue; }
            for (int i = 0; i < 4096; i++) buf[i] = (char) ids[r.nextInt(ids.length)];
            c.setSection(sx, sy, sz, Section.pack(buf, scratch));
        }
        CompoundTag be = new CompoundTag();
        be.putString("id", "minecraft:chest");
        be.putString("CustomName", "\"Loot\"");
        c.blockEntities.put(Clip.key(3, 20, 7), be);
        CompoundTag en = new CompoundTag();
        en.putString("id", "minecraft:item_frame");
        ListTag pos = new ListTag();
        pos.add(DoubleTag.valueOf(1.5)); pos.add(DoubleTag.valueOf(20.5)); pos.add(DoubleTag.valueOf(2.03));
        en.put("Pos", pos);
        c.entities.add(en);
        c.meta.name = "selftest";
        c.meta.hasOrigin = true; c.meta.originX = 100; c.meta.originY = -20; c.meta.originZ = -300;

        for (Formats.Format f : Formats.Format.values()) {
            Path p = dir.resolve("t" + f.ext);
            Formats.write(c, p, f, Progress.NONE, pool, 4, threads);
            Clip back = Formats.read(p, Progress.NONE, pool, threads);
            long bad = 0;
            for (int y = 0; y < c.sizeY; y++) for (int z = 0; z < c.sizeZ; z++) for (int x = 0; x < c.sizeX; x++)
                if (c.state(x, y, z) != back.state(x, y, z)) bad++;
            boolean sizeOk = back.sizeX == c.sizeX && back.sizeY == c.sizeY && back.sizeZ == c.sizeZ;
            boolean beOk = back.blockEntities.containsKey(Clip.key(3, 20, 7));
            boolean enOk = back.entities.size() == 1;
            boolean originOk = f == Formats.Format.LITEMATIC || (back.meta.hasOrigin && back.meta.originX == 100 && back.meta.originY == -20 && back.meta.originZ == -300);
            boolean pass = bad == 0 && sizeOk && beOk && enOk && originOk;
            ok &= pass;
            System.out.printf("[%s] %-11s blocks-wrong=%d size=%s be=%s entity=%s origin=%s  (%,d bytes)%n",
                    pass ? "PASS" : "FAIL", f.id, bad, sizeOk, beOk, enOk, originOk, Files.size(p));
        }

        // Throughput: 512 x 384 x 512 = 100,663,296 blocks of fake terrain.
        BlockPalette bp = new BlockPalette();
        int stone = bp.idOf(Blocks.STONE.defaultBlockState()), dirt = bp.idOf(Blocks.DIRT.defaultBlockState()),
                grass = bp.idOf(Blocks.GRASS_BLOCK.defaultBlockState()), water = bp.idOf(Blocks.WATER.defaultBlockState()),
                ore = bp.idOf(Blocks.IRON_ORE.defaultBlockState()), deep = bp.idOf(Blocks.DEEPSLATE.defaultBlockState());
        Clip big = new Clip(512, 384, 512, 0, 0, 0, bp);
        long t0 = System.nanoTime();
        for (int sy = 0; sy < big.secY; sy++) for (int sz = 0; sz < big.secZ; sz++) for (int sx = 0; sx < big.secX; sx++) {
            if (sy < 4) { big.setSection(sx, sy, sz, Section.uniform(deep)); continue; }
            if (sy < 8) {
                for (int i = 0; i < 4096; i++) buf[i] = (char) (r.nextInt(40) == 0 ? ore : stone);
                big.setSection(sx, sy, sz, Section.pack(buf, scratch));
                continue;
            }
            if (sy == 8) {
                for (int i = 0; i < 4096; i++) {
                    int y = i >> 8, h = 6 + ((i & 15) + ((i >> 4) & 15) + sx + sz) % 5;
                    buf[i] = (char) (y < h - 2 ? stone : y < h ? dirt : y == h ? grass : y < 9 ? water : 0);
                }
                big.setSection(sx, sy, sz, Section.pack(buf, scratch));
            }
        }
        big.meta.name = "big";
        System.out.printf("big clip: %,d blocks, %,d KB in memory, built in %d ms%n", big.volume(), big.memoryBytes() / 1024, (System.nanoTime() - t0) / 1_000_000);
        for (Formats.Format f : new Formats.Format[]{Formats.Format.NIGHTMATIC, Formats.Format.SCHEM, Formats.Format.LITEMATIC}) {
            Path p = dir.resolve("big" + f.ext);
            long w0 = System.nanoTime();
            Formats.write(big, p, f, Progress.NONE, pool, f == Formats.Format.NIGHTMATIC ? 4 : 1, threads);
            long w1 = System.nanoTime();
            Clip back = Formats.read(p, Progress.NONE, pool, threads);
            long w2 = System.nanoTime();
            boolean same = back.state(100, 130, 77) == big.state(100, 130, 77) && back.state(511, 383, 511) == big.state(511, 383, 511)
                    && back.state(3, 70, 9) == big.state(3, 70, 9);
            ok &= same;
            System.out.printf("[%s] %-11s write %,d ms  read %,d ms  file %,d KB%n", same ? "PASS" : "FAIL", f.id,
                    (w1 - w0) / 1_000_000, (w2 - w1) / 1_000_000, Files.size(p) / 1024);
            Files.deleteIfExists(p);
        }
        // An entity just outside the box (a bat at x=-0.4) must not make FAWE reject the .schem
        {
            CompoundTag bat = new CompoundTag();
            bat.putString("id", "minecraft:bat");
            ListTag batPos = new ListTag();
            batPos.add(DoubleTag.valueOf(-0.4)); batPos.add(DoubleTag.valueOf(5.0)); batPos.add(DoubleTag.valueOf(3.0));
            bat.put("Pos", batPos);
            CompoundTag far = bat.copy();
            ListTag fp = new ListTag();
            fp.add(DoubleTag.valueOf(-40.0)); fp.add(DoubleTag.valueOf(5.0)); fp.add(DoubleTag.valueOf(3.0));
            far.put("Pos", fp);
            c.entities.add(bat);
            c.entities.add(far);
            Path p = dir.resolve("neg.schem");
            Formats.write(c, p, Formats.Format.SCHEM, Progress.NONE, pool, 4, threads);
            c.entities.remove(far);
            c.entities.remove(bat);
            CompoundTag root;
            try (java.io.InputStream in = Files.newInputStream(p)) { root = net.minecraft.nbt.NbtIo.readCompressed(in, net.minecraft.nbt.NbtAccounter.unlimitedHeap()); }
            ListTag ents = Nbts.getListOrEmpty(Nbts.getCompoundOrEmpty(root, "Schematic"), "Entities");
            boolean allPos = true, noUuid = true;
            for (int i = 0; i < ents.size(); i++) {
                CompoundTag e = Nbts.getCompoundOrEmpty(ents, i);
                ListTag ep = Nbts.getListOrEmpty(e, "Pos");
                for (int k = 0; k < 3; k++) if (Nbts.getDoubleOr(ep, k, -1) < 0) allPos = false;
                CompoundTag d = Nbts.getCompoundOrEmpty(e, "Data");
                if (d.contains("UUID") || d.contains("Pos") || d.contains("id")) noUuid = false;
            }
            boolean pass = allPos && noUuid && ents.size() == 2;
            ok &= pass;
            System.out.println((pass ? "[PASS]" : "[FAIL]") + " schem entities: " + ents.size() + " kept (expect 2), all Pos >= 0: " + allPos + ", clean Data: " + noUuid);
        }

        // A .litematic cut off in the middle of its block array (what Litematica writes for huge areas)
        {
            Path full = dir.resolve("cut-src.litematic");
            Formats.write(c, full, Formats.Format.LITEMATIC, Progress.NONE, pool, 4, threads);
            byte[] raw;
            try (java.io.InputStream in = new java.util.zip.GZIPInputStream(Files.newInputStream(full))) { raw = in.readAllBytes(); }
            Path cut = dir.resolve("cut.litematic");
            try (java.io.OutputStream o = new java.util.zip.GZIPOutputStream(Files.newOutputStream(cut))) { o.write(raw, 0, raw.length * 6 / 10); }
            boolean pass;
            String info;
            try {
                Clip back = Formats.read(cut, Progress.NONE, pool, threads);
                long same = 0;
                for (int y = 0; y < 10; y++) for (int z = 0; z < c.sizeZ; z++) for (int x = 0; x < c.sizeX; x++)
                    if (c.state(x, y, z) == back.state(x, y, z)) same++;
                pass = back.sizeX == c.sizeX && same == 10L * c.sizeZ * c.sizeX;
                info = "recovered, bottom 10 layers intact: " + pass;
            } catch (Exception e) {
                pass = false;
                info = "threw " + e;
            }
            ok &= pass;
            System.out.println((pass ? "[PASS]" : "[FAIL]") + " truncated litematic: " + info);
        }

        // gradlew formatTest -Dnm.file=<path>: just read a real file and report
        String real = System.getProperty("nm.file");
        if (real != null && !real.isEmpty()) for (String file : real.split(";")) {
            dev.nightmatica.io.StateCodec.unknownStates = 0;
            long tf = System.currentTimeMillis();
            Clip back = Formats.read(Path.of(file), Progress.NONE, pool, threads);
            System.out.println("[FILE] " + file + ": " + back.sizeX + "x" + back.sizeY + "x" + back.sizeZ + ", non-air "
                    + back.countNonAir() + ", entities " + back.entities.size() + ", block entities " + back.blockEntities.size()
                    + ", " + (System.currentTimeMillis() - tf) + " ms");
            int outside = 0;
            for (CompoundTag e : back.entities) {
                ListTag ep = Nbts.getListOrEmpty(e, "Pos");
                double ex = Nbts.getDoubleOr(ep, 0, 0), ey = Nbts.getDoubleOr(ep, 1, 0), ez = Nbts.getDoubleOr(ep, 2, 0);
                if (ex < 0 || ey < 0 || ez < 0 || ex > back.sizeX || ey > back.sizeY || ez > back.sizeZ) outside++;
            }
            System.out.println("[FILE] entities outside the box: " + outside + ", unknown states: " + dev.nightmatica.io.StateCodec.unknownStates);
        }

        System.out.println(ok ? "ALL PASS" : "SOME FAILED");
        System.exit(ok ? 0 : 1);
    }
}
