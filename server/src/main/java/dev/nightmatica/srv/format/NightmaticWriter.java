package dev.nightmatica.srv.format;

import com.sk89q.worldedit.entity.BaseEntity;
import com.sk89q.worldedit.entity.Entity;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardWriter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.util.Location;
import com.sk89q.worldedit.world.block.BaseBlock;
import org.enginehub.linbus.tree.*;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.Future;
import java.util.zip.Deflater;

/**
 * Writes a FAWE clipboard as .nightmatic (so `//schem save name nightmatic` works and the file opens in
 * the Nightmatica client mod). Same layout the mod writes: header, deflated section groups, table,
 * extras, footer.
 */
public final class NightmaticWriter implements ClipboardWriter {
    private static final int GROUP = 512;
    public static final String WRITER = "fawe-night-v1";

    private final OutputStream out;

    public NightmaticWriter(OutputStream out) { this.out = out; }

    @Override
    public void close() throws IOException { out.close(); }

    @Override
    public void write(Clipboard cb) throws IOException {
        BlockVector3 min = cb.getRegion().getMinimumPoint();
        BlockVector3 dim = cb.getDimensions();
        int sx = dim.x(), sy = dim.y(), sz = dim.z();
        int secX = (sx + 15) >> 4, secY = (sy + 15) >> 4, secZ = (sz + 15) >> 4;
        long total = (long) secX * secY * secZ;
        if (total > Integer.MAX_VALUE) throw new IOException("Clipboard too large");

        // global palette: id 0 is always air
        LinkedHashMap<String, Integer> palette = new LinkedHashMap<>();
        palette.put("minecraft:air", 0);
        List<LinCompoundTag> blockEntities = new ArrayList<>();
        long nonAir = 0;

        // encode sections group by group (sequential read of the clipboard, parallel deflate)
        ByteArrayOutputStream body = null;
        List<byte[]> groupsComp = new ArrayList<>();
        List<Integer> groupsRaw = new ArrayList<>();
        int groups = (int) ((total + GROUP - 1) / GROUP);
        ArrayDeque<Future<byte[]>> inflight = new ArrayDeque<>();
        ArrayDeque<Integer> inflightRaw = new ArrayDeque<>();
        int[] ids = new int[4096];
        int level = Env.compression;
        for (int g = 0; g < groups; g++) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(16 * 1024);
            DataOutputStream d = new DataOutputStream(bo);
            int start = g * GROUP, end = (int) Math.min(total, (long) start + GROUP);
            for (int idx = start; idx < end; idx++) {
                int ix = idx % secX, iz = (idx / secX) % secZ, iy = idx / (secX * secZ);
                Arrays.fill(ids, 0);
                int bx = ix << 4, by = iy << 4, bz = iz << 4;
                for (int ly = 0; ly < 16 && by + ly < sy; ly++)
                    for (int lz = 0; lz < 16 && bz + lz < sz; lz++)
                        for (int lx = 0; lx < 16 && bx + lx < sx; lx++) {
                            BlockVector3 p = min.add(bx + lx, by + ly, bz + lz);
                            BaseBlock b = cb.getFullBlock(p);
                            if (b.getBlockType().getMaterial().isAir()) continue;
                            nonAir++;
                            String key = b.toImmutableState().getAsString();
                            Integer id = palette.get(key);
                            if (id == null) { id = palette.size(); palette.put(key, id); }
                            ids[(ly << 8) | (lz << 4) | lx] = id;
                            LinCompoundTag nbt = nbtOf(b);
                            if (nbt != null) {
                                blockEntities.add(LinCompoundTag.builder()
                                        .putIntArray("Pos", new int[]{bx + lx, by + ly, bz + lz})
                                        .put("Data", Convert.without(nbt, "x", "y", "z")).build());
                            }
                        }
                writeSection(d, ids);
            }
            d.flush();
            byte[] raw = bo.toByteArray();
            inflight.add(Env.pool().submit(() -> deflate(raw, level)));
            inflightRaw.add(raw.length);
            while (inflight.size() > Env.threads * 2) {
                groupsComp.add(join(inflight.poll()));
                groupsRaw.add(inflightRaw.poll());
            }
        }
        while (!inflight.isEmpty()) {
            groupsComp.add(join(inflight.poll()));
            groupsRaw.add(inflightRaw.poll());
        }

        // entities, relative to the minimum corner (the mod's convention)
        List<LinCompoundTag> entities = new ArrayList<>();
        for (Entity e : cb.getEntities()) {
            BaseEntity st = e.getState();
            if (st == null) continue;
            Location l = e.getLocation();
            LinCompoundTag nbt = st.getNbtReference() == null ? null : st.getNbtReference().getValue();
            LinCompoundTag.Builder b = nbt == null ? LinCompoundTag.builder() : nbt.toBuilder();
            b.remove("UUID");
            b.putString("id", st.getType().id());
            b.put("Pos", Nbt.doubles(l.x() - min.x(), l.y() - min.y(), l.z() - min.z()));
            List<LinFloatTag> rot = List.of(LinFloatTag.of(l.getYaw()), LinFloatTag.of(l.getPitch()));
            b.put("Rotation", LinListTag.of(LinTagType.floatTag(), rot));
            int[] bp = nbt == null ? null : Nbt.getIntArray(nbt, "block_pos");
            if (bp != null && bp.length == 3) b.putIntArray("block_pos", new int[]{bp[0] - min.x(), bp[1] - min.y(), bp[2] - min.z()});
            entities.add(b.build());
        }

        // header
        LinCompoundTag.Builder h = LinCompoundTag.builder();
        long now = System.currentTimeMillis();
        h.putString("Name", "").putString("Author", "").putString("Description", "Saved by NightmaticaSRV");
        h.putLong("Created", now).putLong("Modified", now);
        h.putInt("DataVersion", Convert.dataVersion());
        h.putString("Dimension", "");
        BlockVector3 o = cb.getOrigin();
        h.putByte("HasOrigin", (byte) 1);
        h.putIntArray("Origin", new int[]{min.x(), min.y(), min.z()});
        h.putIntArray("Size", new int[]{sx, sy, sz});
        h.putIntArray("Off", new int[3]);
        h.putLong("NonAir", nonAir).putLong("Missing", 0);
        h.putInt("BlockEntities", blockEntities.size()).putInt("Entities", entities.size()).putInt("Group", GROUP);
        h.putString("Writer", WRITER);
        h.putIntArray("CopyOrigin", new int[]{o.x(), o.y(), o.z()});
        List<LinStringTag> pal = new ArrayList<>();
        for (String s : palette.keySet()) pal.add(LinStringTag.of(s));
        h.put("Palette", LinListTag.of(LinTagType.stringTag(), pal));
        byte[] header = Nbt.writeRoot(h.build());

        DataOutputStream d = new DataOutputStream(new BufferedOutputStream(out, 1 << 20));
        d.write(NightmaticReader.MAGIC);
        d.writeInt(1);
        d.writeInt(header.length);
        d.write(header);
        long pos = 16L + header.length;
        long[] offsets = new long[groupsComp.size()];
        for (int i = 0; i < groupsComp.size(); i++) {
            offsets[i] = pos;
            d.write(groupsComp.get(i));
            pos += groupsComp.get(i).length;
        }
        long tableOffset = pos;
        d.writeInt(groupsComp.size());
        for (int i = 0; i < groupsComp.size(); i++) {
            d.writeLong(offsets[i]);
            d.writeInt(groupsComp.get(i).length);
            d.writeInt(groupsRaw.get(i));
        }
        pos += 4 + groupsComp.size() * 16L;
        long extrasOffset = pos;
        byte[] extras = Nbt.writeGzip(LinCompoundTag.builder()
                .put("BlockEntities", Nbt.compounds(blockEntities))
                .put("Entities", Nbt.compounds(entities)).build());
        d.writeInt(extras.length);
        d.write(extras);
        d.writeLong(tableOffset);
        d.writeLong(extrasOffset);
        d.write(NightmaticReader.END);
        d.flush();
    }

    private static LinCompoundTag nbtOf(BaseBlock b) {
        try {
            var ref = b.getNbtReference();
            return ref == null ? null : ref.getValue();
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] join(Future<byte[]> f) throws IOException {
        try {
            return f.get();
        } catch (Exception e) {
            throw new IOException("Compression failed", e);
        }
    }

    static void writeSection(DataOutputStream d, int[] ids) throws IOException {
        int first = ids[0];
        boolean uniform = true;
        for (int v : ids) if (v != first) { uniform = false; break; }
        if (uniform) {
            d.writeByte(0);
            writeVar(d, first);
            return;
        }
        HashMap<Integer, Integer> local = new HashMap<>();
        int[] pal = new int[4096];
        int n = 0;
        int[] li = new int[4096];
        for (int i = 0; i < 4096; i++) {
            Integer l = local.get(ids[i]);
            if (l == null) { l = n; local.put(ids[i], n); pal[n++] = ids[i]; }
            li[i] = l;
        }
        int bits = Math.max(1, 32 - Integer.numberOfLeadingZeros(n - 1));
        int per = 64 / bits;
        long[] data = new long[(4096 + per - 1) / per];
        for (int i = 0; i < 4096; i++) data[i / per] |= ((long) li[i]) << ((i % per) * bits);
        d.writeByte(1);
        writeVar(d, n);
        for (int i = 0; i < n; i++) writeVar(d, pal[i]);
        d.writeByte(bits);
        for (long l : data) d.writeLong(l);
    }

    static void writeVar(DataOutput out, int v) throws IOException {
        while ((v & ~0x7F) != 0) {
            out.writeByte((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.writeByte(v);
    }

    static byte[] deflate(byte[] raw, int level) {
        Deflater def = new Deflater(level, true);
        try {
            def.setInput(raw);
            def.finish();
            byte[] out = new byte[Math.max(256, raw.length / 3)];
            int n = 0;
            while (!def.finished()) {
                if (n == out.length) out = Arrays.copyOf(out, out.length * 2);
                n += def.deflate(out, n, out.length - n);
            }
            return Arrays.copyOf(out, n);
        } finally {
            def.end();
        }
    }

    static ByteBuffer unused() { return null; }
}
