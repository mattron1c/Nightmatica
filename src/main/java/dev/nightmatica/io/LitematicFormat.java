package dev.nightmatica.io;

import dev.nightmatica.compat.Nbts;
import dev.nightmatica.schematic.BlockPalette;
import dev.nightmatica.schematic.Clip;
import dev.nightmatica.schematic.ClipMeta;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.state.BlockState;

import java.io.BufferedInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;

/**
 * Litematica's .litematic format (clean-room implementation of the documented NBT layout; no Litematica
 * code). Writes one region at version 7, reads any number of regions (merged into one clip).
 */
public final class LitematicFormat {
    private LitematicFormat() {}

    static int bitsFor(int paletteSize) {
        return Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, paletteSize - 1)));
    }

    public static void write(Clip clip, Path file, Progress progress, ExecutorService pool, int level, int threads) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".part");
        List<BlockState> pal = clip.palette.snapshot();
        long volume = clip.volume();
        int bits = bitsFor(pal.size());
        long longs = (volume * bits + 63) / 64;
        if (longs > Integer.MAX_VALUE - 16) throw new IOException("Area too large for a .litematic file. Save as .nightmatic instead.");
        ClipMeta m = clip.meta;
        long nonAir = m.nonAir >= 0 ? m.nonAir : clip.countNonAir();
        progress.begin("Writing .litematic", volume);
        try (OutputStream fos = Files.newOutputStream(tmp);
             ParallelGzipOutputStream gz = new ParallelGzipOutputStream(new java.io.BufferedOutputStream(fos, 1 << 20), pool, level, threads);
             NbtOut n = new NbtOut(gz)) {
            n.beginRoot("");
            n.writeInt("MinecraftDataVersion", StateCodec.currentDataVersion());
            n.writeInt("Version", 7);
            n.writeInt("SubVersion", 1);

            n.beginCompound("Metadata");
            n.writeString("Name", m.name);
            n.writeString("Author", m.author);
            n.writeString("Description", m.description == null ? "" : m.description);
            n.writeInt("RegionCount", 1);
            n.writeInt("TotalBlocks", (int) Math.min(Integer.MAX_VALUE, nonAir));
            n.writeInt("TotalVolume", (int) Math.min(Integer.MAX_VALUE, volume));
            n.writeLong("TimeCreated", m.created);
            n.writeLong("TimeModified", m.modified);
            n.beginCompound("EnclosingSize");
            n.writeInt("x", clip.sizeX); n.writeInt("y", clip.sizeY); n.writeInt("z", clip.sizeZ);
            n.endCompound();
            if (m.preview != null && m.previewW == m.previewH) n.writeIntArray("PreviewImageData", m.preview);
            n.endCompound();

            n.beginCompound("Regions");
            n.beginCompound(m.name.isEmpty() ? "Main" : m.name);
            n.beginCompound("Position");
            n.writeInt("x", 0); n.writeInt("y", 0); n.writeInt("z", 0);
            n.endCompound();
            n.beginCompound("Size");
            n.writeInt("x", clip.sizeX); n.writeInt("y", clip.sizeY); n.writeInt("z", clip.sizeZ);
            n.endCompound();

            n.beginList("BlockStatePalette", NbtOut.COMPOUND, pal.size());
            for (BlockState s : pal) n.writeListElement(StateCodec.toCompound(s));

            n.beginLongArray("BlockStates", (int) longs);
            DataOutputStream o = n.out;
            long[] acc = {0};
            int[] accBits = {0};
            long[] written = {0};
            long[] done = {0};
            final int b = bits;
            clip.streamYZX(id -> {
                acc[0] |= ((long) id) << accBits[0];
                accBits[0] += b;
                if (accBits[0] >= 64) {
                    o.writeLong(acc[0]);
                    written[0]++;
                    accBits[0] -= 64;
                    acc[0] = accBits[0] > 0 ? ((long) id) >>> (b - accBits[0]) : 0L;
                }
                if ((++done[0] & 0xFFFFF) == 0) progress.set(done[0]);
            });
            if (accBits[0] > 0) { o.writeLong(acc[0]); written[0]++; }
            while (written[0] < longs) { o.writeLong(0L); written[0]++; }

            n.beginList("TileEntities", NbtOut.COMPOUND, clip.blockEntities.size());
            for (Long2ObjectMap.Entry<CompoundTag> e : clip.blockEntities.long2ObjectEntrySet()) {
                CompoundTag t = e.getValue().copy();
                long k = e.getLongKey();
                t.putInt("x", Clip.keyX(k)); t.putInt("y", Clip.keyY(k)); t.putInt("z", Clip.keyZ(k));
                n.writeListElement(t);
            }
            n.beginList("Entities", NbtOut.COMPOUND, clip.entities.size());
            for (CompoundTag e : clip.entities) n.writeListElement(e);
            n.beginList("PendingBlockTicks", NbtOut.COMPOUND, 0);
            n.beginList("PendingFluidTicks", NbtOut.COMPOUND, 0);
            n.endCompound(); // region
            n.endCompound(); // Regions
            n.endCompound(); // root
        }
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private record Region(String name, CompoundTag tag, int minX, int minY, int minZ, int sx, int sy, int sz, int px, int py, int pz) {}

    public static Clip read(Path file, Progress progress) throws IOException {
        progress.begin("Reading .litematic", 1);
        CompoundTag root;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file), 1 << 16)) {
            root = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
        } catch (IOException | RuntimeException e) {
            // Litematica cuts very large saves off mid-file; recover whatever made it to disk
            LenientNbt.Result r = LenientNbt.readCompressed(file);
            if (r.truncatedAt == null) throw e instanceof IOException io ? io : new IOException(e);
            root = r.root;
            String msg = file.getFileName() + " is incomplete (Litematica stopped writing it at " + r.truncatedAt
                    + "). Recovered everything before that point; the rest is air and its entities / block entities are missing.";
            dev.nightmatica.Nightmatica.LOG.warn(msg);
            try { dev.nightmatica.Nightmatica.warn(msg); } catch (Throwable ignored) {}
        }
        int dataVersion = Nbts.getIntOr(root, "MinecraftDataVersion", 0);
        CompoundTag regionsTag = Nbts.getCompoundOrEmpty(root, "Regions");
        List<Region> regions = new ArrayList<>();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (String name : Nbts.keySet(regionsTag)) {
            CompoundTag r = Nbts.getCompoundOrEmpty(regionsTag, name);
            CompoundTag p = Nbts.getCompoundOrEmpty(r, "Position"), s = Nbts.getCompoundOrEmpty(r, "Size");
            int px = Nbts.getIntOr(p, "x", 0), py = Nbts.getIntOr(p, "y", 0), pz = Nbts.getIntOr(p, "z", 0);
            if (!r.contains("Size") && Nbts.keySet(regionsTag).size() == 1) {
                // a cut-off file lost Position/Size (Litematica writes them after the blocks):
                // a single region is the whole enclosing box
                s = Nbts.getCompoundOrEmpty(Nbts.getCompoundOrEmpty(root, "Metadata"), "EnclosingSize");
            }
            int sx = Nbts.getIntOr(s, "x", 0), sy = Nbts.getIntOr(s, "y", 0), sz = Nbts.getIntOr(s, "z", 0);
            if (sx == 0 || sy == 0 || sz == 0) continue;
            int rx = px + (sx < 0 ? sx + 1 : 0), ry = py + (sy < 0 ? sy + 1 : 0), rz = pz + (sz < 0 ? sz + 1 : 0);
            Region reg = new Region(name, r, rx, ry, rz, Math.abs(sx), Math.abs(sy), Math.abs(sz), px, py, pz);
            regions.add(reg);
            minX = Math.min(minX, rx); minY = Math.min(minY, ry); minZ = Math.min(minZ, rz);
            maxX = Math.max(maxX, rx + reg.sx); maxY = Math.max(maxY, ry + reg.sy); maxZ = Math.max(maxZ, rz + reg.sz);
        }
        if (regions.isEmpty()) throw new IOException("Litematic has no regions");

        BlockPalette palette = new BlockPalette();
        Clip clip = new Clip(maxX - minX, maxY - minY, maxZ - minZ, 0, 0, 0, palette);
        Clip.Builder b = new Clip.Builder(clip);
        long total = 0;
        for (Region r : regions) total += (long) r.sx * r.sy * r.sz;
        progress.begin("Decoding blocks", total);
        long done = 0;
        boolean single = regions.size() == 1;
        for (Region r : regions) {
            ListTag palTag = Nbts.getListOrEmpty(r.tag, "BlockStatePalette");
            int[] remap = new int[Math.max(1, palTag.size())];
            for (int i = 0; i < palTag.size(); i++) remap[i] = palette.idOf(StateCodec.fromTag(palTag.get(i), dataVersion));
            long[] arr = Nbts.getLongArray(r.tag, "BlockStates", new long[0]);
            int bits = bitsFor(palTag.size());
            long mask = (1L << bits) - 1;
            int ox = r.minX - minX, oy = r.minY - minY, oz = r.minZ - minZ;
            long idx = 0;
            int lastRow = 0;
            for (int y = 0; y < r.sy; y++) {
                if (single && ((y + oy) >> 4) != lastRow) {
                    lastRow = (y + oy) >> 4;
                    b.packRowsBelow(lastRow);
                }
                for (int z = 0; z < r.sz; z++) {
                    for (int x = 0; x < r.sx; x++, idx++) {
                        long start = idx * bits;
                        int si = (int) (start >> 6);
                        int ei = (int) (((idx + 1) * bits - 1) >> 6);
                        int off = (int) (start & 63);
                        if (ei >= arr.length) continue;
                        int v = si == ei ? (int) ((arr[si] >>> off) & mask)
                                : (int) (((arr[si] >>> off) | (arr[ei] << (64 - off))) & mask);
                        int id = v < remap.length ? remap[v] : 0;
                        if (id != 0) b.set(x + ox, y + oy, z + oz, id);
                    }
                }
                done += (long) r.sx * r.sz;
                progress.set(done);
            }
            for (Tag t : Nbts.getListOrEmpty(r.tag, "TileEntities")) {
                if (!(t instanceof CompoundTag be)) continue;
                CompoundTag nbt = be.copy();
                int x = Nbts.getIntOr(nbt, "x", -1), y = Nbts.getIntOr(nbt, "y", -1), z = Nbts.getIntOr(nbt, "z", -1);
                nbt.remove("x"); nbt.remove("y"); nbt.remove("z");
                if (x < 0 || y < 0 || z < 0 || x >= r.sx || y >= r.sy || z >= r.sz) continue;
                if (!nbt.contains("id")) {
                    // Old Litematica versions omit the id; infer it from the block.
                    var st = clip.state(x + ox, y + oy, z + oz);
                    if (st.getBlock() instanceof net.minecraft.world.level.block.EntityBlock eb) {
                        var be0 = eb.newBlockEntity(net.minecraft.core.BlockPos.ZERO, st);
                        if (be0 != null) {
                            var key = net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be0.getType());
                            if (key != null) nbt.putString("id", key.toString());
                        }
                    }
                }
                clip.blockEntities.put(Clip.key(x + ox, y + oy, z + oz), StateCodec.fixBlockEntity(nbt, dataVersion));
            }
            for (Tag t : Nbts.getListOrEmpty(r.tag, "Entities")) {
                if (!(t instanceof CompoundTag en)) continue;
                CompoundTag nbt = StateCodec.fixEntity(en.copy(), dataVersion);
                if (Nbts.getStringOr(nbt, "id", "").isEmpty()) continue;
                // Litematica stores entity positions relative to the region's Position corner
                // (which is not the minimum corner when a region has a negative size)
                EntityFix.shift(nbt, -(r.px - minX), -(r.py - minY), -(r.pz - minZ));
                clip.entities.add(EntityFix.normalize(nbt, clip.sizeX, clip.sizeY, clip.sizeZ));
            }
        }
        b.build();

        ClipMeta m = clip.meta;
        CompoundTag md = Nbts.getCompoundOrEmpty(root, "Metadata");
        m.sourceFormat = "litematic";
        m.dataVersion = dataVersion;
        m.name = Nbts.getStringOr(md, "Name", SchemFormat.stripExt(file.getFileName().toString()));
        m.author = Nbts.getStringOr(md, "Author", "");
        m.description = Nbts.getStringOr(md, "Description", "");
        m.created = Nbts.getLongOr(md, "TimeCreated", SchemFormat.fileTime(file));
        m.modified = Nbts.getLongOr(md, "TimeModified", m.created);
        int[] prev = Nbts.getIntArray(md, "PreviewImageData", null);
        if (prev != null) {
            int side = (int) Math.round(Math.sqrt(prev.length));
            if (side * side == prev.length && side > 0) {
                m.preview = prev; m.previewW = side; m.previewH = side;
            }
        }
        return clip;
    }
}
