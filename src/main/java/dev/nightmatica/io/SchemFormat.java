package dev.nightmatica.io;

import dev.nightmatica.compat.Nbts;
import dev.nightmatica.schematic.BlockPalette;
import dev.nightmatica.schematic.Clip;
import dev.nightmatica.schematic.ClipMeta;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.IntArrayTag;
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
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * Sponge Schematic (.schem). Writes version 3 - the format FastAsyncWorldEdit and WorldEdit save by
 * default - and reads versions 1, 2 and 3.
 *
 * Placement: Offset is [0,0,0] and Metadata.WorldEdit.Origin is the world corner the region was copied
 * from. WorldEdit computes min = Offset + Origin and uses Origin as the clipboard origin, so
 * {@code //paste} puts the corner at your feet and {@code //paste -o} puts the build back where it was.
 */
public final class SchemFormat {
    private SchemFormat() {}

    public static void write(Clip clip, Path file, Progress progress, ExecutorService pool, int level, int threads) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".part");
        List<BlockState> pal = clip.palette.snapshot();
        long volume = clip.volume();
        progress.begin("Measuring", 1);

        // Exact varint byte length (NBT needs the array length before the data) from a parallel histogram.
        long[] dataLen = {clip.varintBytes()};
        if (dataLen[0] > Integer.MAX_VALUE - 16)
            throw new IOException("Too many blocks for one .schem byte array (" + volume + "). Save as .nightmatic instead.");

        progress.begin("Writing .schem", volume);
        try (OutputStream fos = Files.newOutputStream(tmp);
             ParallelGzipOutputStream gz = new ParallelGzipOutputStream(new java.io.BufferedOutputStream(fos, 1 << 20), pool, level, threads);
             NbtOut n = new NbtOut(gz)) {
            n.beginRoot("");
            n.beginCompound("Schematic");
            n.writeInt("Version", 3);
            n.writeInt("DataVersion", StateCodec.currentDataVersion());
            n.writeShort("Width", (short) clip.sizeX);
            n.writeShort("Height", (short) clip.sizeY);
            n.writeShort("Length", (short) clip.sizeZ);
            n.writeIntArray("Offset", 0, 0, 0);

            ClipMeta m = clip.meta;
            n.beginCompound("Metadata");
            n.writeString("Name", m.name);
            n.writeString("Author", m.author);
            n.writeLong("Date", m.created);
            n.beginCompound("WorldEdit");
            n.writeString("Version", "nightmatica");
            n.writeString("EditingPlatform", "nightmatica");
            if (m.hasOrigin) n.writeIntArray("Origin", m.originX, m.originY, m.originZ);
            else n.writeIntArray("Origin", 0, 0, 0);
            n.endCompound();
            n.beginCompound("Nightmatica");
            n.writeString("Dimension", m.dimension == null ? "" : m.dimension);
            n.writeByte("HasOrigin", m.hasOrigin ? 1 : 0);
            n.writeString("Description", m.description == null ? "" : m.description);
            n.writeString("Writer", dev.nightmatica.FileUpgrade.WRITER);
            n.endCompound();
            n.endCompound();

            n.beginCompound("Blocks");
            n.beginCompound("Palette");
            for (int i = 0; i < pal.size(); i++) n.writeInt(StateCodec.serialize(pal.get(i)), i);
            n.endCompound();
            n.beginByteArray("Data", (int) dataLen[0]);
            DataOutputStream o = n.out;
            clip.writeVarintsYZX(o, progress::set);
            writeBlockEntitiesV3(n, clip);
            n.endCompound(); // Blocks

            writeEntitiesV3(n, clip, m);
            n.endCompound(); // Schematic
            n.endCompound(); // root
        }
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static void writeBlockEntitiesV3(NbtOut n, Clip clip) throws IOException {
        n.beginList("BlockEntities", NbtOut.COMPOUND, clip.blockEntities.size());
        for (Long2ObjectMap.Entry<CompoundTag> e : clip.blockEntities.long2ObjectEntrySet()) {
            long k = e.getLongKey();
            CompoundTag data = e.getValue().copy();
            String id = Nbts.getStringOr(data, "id", "");
            data.remove("id"); data.remove("x"); data.remove("y"); data.remove("z");
            CompoundTag be = new CompoundTag();
            be.put("Pos", new IntArrayTag(new int[]{Clip.keyX(k), Clip.keyY(k), Clip.keyZ(k)}));
            be.putString("Id", id);
            be.put("Data", data);
            n.writeListElement(be);
        }
    }

    /**
     * Sponge v3 entities the way WorldEdit/FAWE write them: top-level Pos relative to the schematic's
     * minimum corner, Id, and Data = the rest of the entity NBT without id / Pos / UUID. Hanging entities'
     * block_pos inside Data is in world space (min + relative), like in a schematic FAWE saved itself,
     * so FAWE's transform moves item frames and paintings along with the paste.
     */
    private static void writeEntitiesV3(NbtOut n, Clip clip, ClipMeta m) throws IOException {
        List<CompoundTag> list = new ArrayList<>();
        // FAWE's .schem reader aborts the WHOLE file ("Missing position for entity ...") when any entity has a
        // negative coordinate, so entities hanging just outside the box are pulled in and far-away ones dropped
        for (CompoundTag src : clip.entities) {
            if (Nbts.getStringOr(src, "id", "").isEmpty()) continue;
            CompoundTag fit = EntityFix.fitInside(src, clip.sizeX, clip.sizeY, clip.sizeZ);
            if (fit != null) list.add(fit);
        }
        int ox = m.hasOrigin ? m.originX : 0, oy = m.hasOrigin ? m.originY : 0, oz = m.hasOrigin ? m.originZ : 0;
        n.beginList("Entities", NbtOut.COMPOUND, list.size());
        for (CompoundTag src : list) {
            CompoundTag data = src.copy();
            String id = Nbts.getStringOr(data, "id", "");
            ListTag pos = Nbts.getListOrEmpty(data, "Pos");
            data.remove("id");
            data.remove("Pos");
            data.remove("UUID");
            worldSpace(data, ox, oy, oz);
            CompoundTag e = new CompoundTag();
            ListTag p = new ListTag();
            for (int i = 0; i < 3; i++) p.add(DoubleTag.valueOf(Nbts.getDoubleOr(pos, i, 0)));
            e.put("Pos", p);
            e.putString("Id", id);
            e.put("Data", data);
            n.writeListElement(e);
        }
    }

    /** block_pos relative -> world space (recursively for passengers, whose Pos is moved too). */
    private static void worldSpace(CompoundTag t, int ox, int oy, int oz) {
        int[] bp = EntityFix.blockPos(t);
        if (bp != null) EntityFix.setBlockPos(t, bp[0] + ox, bp[1] + oy, bp[2] + oz);
        for (Tag pt : Nbts.getListOrEmpty(t, "Passengers")) {
            if (!(pt instanceof CompoundTag pc)) continue;
            pc.remove("UUID");
            EntityFix.shift(pc, -ox, -oy, -oz);
        }
    }

    // ------------------------------------------------------------------ reading

    public static Clip read(Path file, Progress progress) throws IOException {
        progress.begin("Reading .schem", 1);
        CompoundTag root;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file), 1 << 16)) {
            root = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
        }
        CompoundTag s = root.get("Schematic") instanceof CompoundTag sc ? sc : root;
        int version = Nbts.getIntOr(s, "Version", 2);
        int dataVersion = Nbts.getIntOr(s, "DataVersion", 0);
        int w = Nbts.getShortOr(s, "Width", (short) 0) & 0xFFFF;
        int h = Nbts.getShortOr(s, "Height", (short) 0) & 0xFFFF;
        int l = Nbts.getShortOr(s, "Length", (short) 0) & 0xFFFF;
        if (w == 0 || h == 0 || l == 0) throw new IOException("Not a Sponge schematic (missing Width/Height/Length)");

        CompoundTag paletteTag;
        byte[] data;
        ListTag beList;
        if (version >= 3) {
            CompoundTag blocks = Nbts.getCompoundOrEmpty(s, "Blocks");
            paletteTag = Nbts.getCompoundOrEmpty(blocks, "Palette");
            data = Nbts.getByteArray(blocks, "Data", new byte[0]);
            beList = Nbts.getListOrEmpty(blocks, "BlockEntities");
        } else {
            paletteTag = Nbts.getCompoundOrEmpty(s, "Palette");
            data = Nbts.getByteArray(s, "BlockData", new byte[0]);
            beList = s.get("BlockEntities") instanceof ListTag bl ? bl : Nbts.getListOrEmpty(s, "TileEntities");
        }

        int maxId = 0;
        for (String k : Nbts.keySet(paletteTag)) maxId = Math.max(maxId, Nbts.getIntOr(paletteTag, k, 0));
        List<BlockState> raw = new ArrayList<>(java.util.Collections.nCopies(maxId + 1, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState()));
        for (String k : Nbts.keySet(paletteTag)) raw.set(Nbts.getIntOr(paletteTag, k, 0), StateCodec.parse(k, dataVersion));

        // Remap to a palette whose id 0 is air (the clip relies on that for "empty").
        BlockPalette palette = new BlockPalette();
        int[] remap = new int[raw.size()];
        for (int i = 0; i < raw.size(); i++) remap[i] = palette.idOf(raw.get(i));

        Clip clip = new Clip(w, h, l, 0, 0, 0, palette);
        Clip.Builder b = new Clip.Builder(clip);
        long volume = (long) w * h * l;
        progress.begin("Decoding blocks", volume);
        int pos = 0;
        long index = 0;
        int lastRow = 0;
        for (int y = 0; y < h; y++) {
            if ((y >> 4) != lastRow) {
                lastRow = y >> 4;
                b.packRowsBelow(lastRow);
            }
            for (int z = 0; z < l; z++) {
                for (int x = 0; x < w; x++) {
                    int v = 0, shift = 0, bt;
                    do {
                        if (pos >= data.length) throw new IOException("Block data ends early at block " + index);
                        bt = data[pos++];
                        v |= (bt & 0x7F) << shift;
                        shift += 7;
                    } while ((bt & 0x80) != 0);
                    b.set(x, y, z, v < remap.length ? remap[v] : 0);
                    index++;
                }
            }
            progress.set(index);
        }
        data = null;
        b.build();

        for (Tag t : beList) {
            if (!(t instanceof CompoundTag be)) continue;
            int[] p = Nbts.getIntArray(be, "Pos", null);
            if (p == null || p.length < 3) continue;
            CompoundTag nbt;
            if (version >= 3) {
                nbt = Nbts.getCompoundOrEmpty(be, "Data").copy();
            } else {
                nbt = be.copy();
                nbt.remove("Pos");
                nbt.remove("Id");
            }
            nbt.putString("id", Nbts.getStringOr(be, "Id", Nbts.getStringOr(nbt, "id", "")));
            nbt = StateCodec.fixBlockEntity(nbt, dataVersion);
            if (p[0] >= 0 && p[1] >= 0 && p[2] >= 0 && p[0] < w && p[1] < h && p[2] < l)
                clip.blockEntities.put(Clip.key(p[0], p[1], p[2]), nbt);
        }

        ClipMeta m = clip.meta;
        CompoundTag md0 = Nbts.getCompoundOrEmpty(s, "Metadata");
        int[] off0 = Nbts.getIntArray(s, "Offset", new int[3]);
        if (off0.length < 3) off0 = new int[3];
        int[] origin0 = Nbts.getIntArray(Nbts.getCompoundOrEmpty(md0, "WorldEdit"), "Origin", null);
        // world position of the clip's minimum corner (what entity coordinates are measured from)
        int minX = off0[0], minY = off0[1], minZ = off0[2];
        if (version >= 3 && origin0 != null && origin0.length >= 3) { minX += origin0[0]; minY += origin0[1]; minZ += origin0[2]; }
        for (Tag t : Nbts.getListOrEmpty(s, "Entities")) {
            if (!(t instanceof CompoundTag en)) continue;
            CompoundTag nbt = version >= 3 ? Nbts.getCompoundOrEmpty(en, "Data").copy() : en.copy();
            nbt.remove("Id");
            String id = Nbts.getStringOr(en, "Id", Nbts.getStringOr(nbt, "id", ""));
            if (id.isEmpty()) continue;
            nbt.putString("id", id);
            ListTag p = Nbts.getListOrEmpty(en, "Pos");
            nbt.put("Pos", p.copy());
            nbt = StateCodec.fixEntity(nbt, dataVersion);
            if (version >= 3) {
                // Pos is already relative; block_pos inside Data is world space
                int[] bp = EntityFix.blockPos(nbt);
                if (bp != null) EntityFix.setBlockPos(nbt, bp[0] - minX, bp[1] - minY, bp[2] - minZ);
            } else {
                // v1/v2 store world-space positions; Offset is the minimum corner
                EntityFix.shift(nbt, minX, minY, minZ);
            }
            clip.entities.add(EntityFix.normalize(nbt, w, h, l));
        }

        m.sourceFormat = "schem";
        m.dataVersion = dataVersion;
        m.name = stripExt(file.getFileName().toString());
        CompoundTag md = Nbts.getCompoundOrEmpty(s, "Metadata");
        m.name = Nbts.getStringOr(md, "Name", m.name);
        m.author = Nbts.getStringOr(md, "Author", "");
        m.created = Nbts.getLongOr(md, "Date", fileTime(file));
        CompoundTag nm = Nbts.getCompoundOrEmpty(md, "Nightmatica");
        m.dimension = Nbts.getStringOr(nm, "Dimension", "");
        m.description = Nbts.getStringOr(nm, "Description", "");
        int[] off = Nbts.getIntArray(s, "Offset", new int[3]);
        if (version >= 3) {
            int[] origin = Nbts.getIntArray(Nbts.getCompoundOrEmpty(md, "WorldEdit"), "Origin", null);
            boolean known = Nbts.getByteOr(nm, "HasOrigin", (byte) (origin != null ? 1 : 0)) != 0;
            if (origin != null && known && off.length >= 3) {
                m.hasOrigin = true;
                m.originX = origin[0] + off[0]; m.originY = origin[1] + off[1]; m.originZ = origin[2] + off[2];
            }
        } else if (off.length >= 3) {
            // v2: Offset is the world minimum the clipboard was copied from.
            m.hasOrigin = true;
            m.originX = off[0]; m.originY = off[1]; m.originZ = off[2];
        }
        return clip;
    }

    static long fileTime(Path f) {
        try { return Files.getLastModifiedTime(f).toMillis(); } catch (IOException e) { return System.currentTimeMillis(); }
    }

    static String stripExt(String n) {
        int d = n.lastIndexOf('.');
        return d > 0 ? n.substring(0, d) : n;
    }

}
