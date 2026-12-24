package dev.nightmatica.srv.format;

import com.sk89q.worldedit.extent.clipboard.BlockArrayClipboard;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardReader;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.util.concurrency.LazyReference;
import com.sk89q.worldedit.world.block.BlockState;
import org.enginehub.linbus.tree.LinCompoundTag;
import org.enginehub.linbus.tree.LinStringTag;
import org.enginehub.linbus.tree.LinTag;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.zip.Inflater;

/**
 * Reads Nightmatica's .nightmatic straight into a FAWE clipboard. Section groups are inflated and parsed
 * on several threads while the calling thread writes blocks, and uniform sections (all air, all stone)
 * cost almost nothing - that is what makes it faster than loading the same area as a .schem.
 */
public final class NightmaticReader implements ClipboardReader {
    public static final byte[] MAGIC = "NIGHTMTC".getBytes(StandardCharsets.US_ASCII);
    public static final byte[] END = "NMTC_END".getBytes(StandardCharsets.US_ASCII);

    private final InputStream in;
    private final Path file;

    public NightmaticReader(InputStream in) { this.in = in; this.file = null; }
    public NightmaticReader(Path file) { this.in = null; this.file = file; }

    /** Header NBT and where the body starts. */
    public record Header(LinCompoundTag tag, long bodyStart) {
        public int[] size() {
            int[] s = Nbt.getIntArray(tag, "Size");
            return s == null || s.length < 3 ? new int[]{1, 1, 1} : s;
        }
        public String name() { return Nbt.getString(tag, "Name", ""); }
        public String author() { return Nbt.getString(tag, "Author", ""); }
        public long nonAir() { return Nbt.getLong(tag, "NonAir", -1); }
        public int entities() { return Nbt.getInt(tag, "Entities", 0); }
        public int blockEntities() { return Nbt.getInt(tag, "BlockEntities", 0); }
        public int dataVersion() { return Nbt.getInt(tag, "DataVersion", 0); }
        public boolean hasOrigin() { return Nbt.getBool(tag, "HasOrigin", false); }
        public int[] origin() {
            int[] o = Nbt.getIntArray(tag, "Origin");
            return o == null || o.length < 3 ? new int[3] : o;
        }
        public int paletteSize() { return Nbt.getList(tag, "Palette").size(); }
    }

    public static Header readHeader(Source src) throws IOException {
        if (src.size() < 40) throw new IOException("Not a .nightmatic file");
        ByteBuffer b = src.buffer(0, 16);
        byte[] mg = new byte[8];
        b.get(mg);
        if (!Arrays.equals(mg, MAGIC)) throw new IOException("Not a .nightmatic file");
        int v = b.getInt();
        if (v > 1) throw new IOException(".nightmatic format " + v + " is newer than this NightmaticaSRV");
        int len = b.getInt();
        if (len <= 0 || len > src.size()) throw new IOException("Corrupt .nightmatic header");
        LinCompoundTag h = Nbt.readRoot(new DataInputStream(new ByteArrayInputStream(src.read(16, len))));
        return new Header(h, 16L + len);
    }

    public static Header readHeader(Path p) throws IOException {
        try (Source s = Source.of(p)) {
            return readHeader(s);
        }
    }

    @Override
    public Clipboard read(UUID uuid, Function<BlockVector3, Clipboard> provider) throws IOException {
        try (Source src = file != null ? Source.of(file) : Source.spool(in, Env.tmpDir)) {
            return read(src, uuid == null ? UUID.randomUUID() : uuid, null);
        }
    }

    @Override
    public void close() throws IOException {
        if (in != null) in.close();
    }

    /** Progress callback: (done, total) sections. */
    public interface Progress { void update(long done, long total); }

    public static Clipboard read(Source src, UUID uuid, Progress progress) throws IOException {
        Header header = readHeader(src);
        LinCompoundTag h = header.tag();
        int dv = header.dataVersion();
        int[] size = header.size();
        int[] off = Nbt.getIntArray(h, "Off");
        if (off == null || off.length < 3) off = new int[3];
        int sizeX = size[0], sizeY = size[1], sizeZ = size[2];
        int offX = off[0], offY = off[1], offZ = off[2];
        int secX = (offX + sizeX + 15) >> 4, secY = (offY + sizeY + 15) >> 4, secZ = (offZ + sizeZ + 15) >> 4;
        long totalSections = (long) secX * secY * secZ;
        int group = Math.max(1, Nbt.getInt(h, "Group", 512));

        List<LinTag<?>> palTags = Nbt.getList(h, "Palette");
        int[] unknown = {0};
        BlockState[] states = new BlockState[Math.max(1, palTags.size())];
        for (int i = 0; i < palTags.size(); i++) {
            String s = palTags.get(i) instanceof LinStringTag st ? st.value() : "minecraft:air";
            states[i] = Convert.state(s, dv, unknown);
        }
        if (palTags.isEmpty()) { states[0] = Convert.state("minecraft:air", 0, null); }

        BlockVector3 min = header.hasOrigin()
                ? BlockVector3.at(header.origin()[0], header.origin()[1], header.origin()[2])
                : BlockVector3.at(0, 0, 0);
        BlockVector3 max = min.add(sizeX - 1, sizeY - 1, sizeZ - 1);
        BlockArrayClipboard cb = new BlockArrayClipboard(new CuboidRegion(min, max), uuid);
        cb.setOrigin(min);

        // footer -> group table
        long fsz = src.size();
        ByteBuffer fb = src.buffer(fsz - 24, 24);
        long tableOffset = fb.getLong(), extrasOffset = fb.getLong();
        byte[] end = new byte[8];
        fb.get(end);
        if (!Arrays.equals(end, END)) throw new IOException("Truncated .nightmatic file (no footer) - was the upload complete?");
        int groups = src.buffer(tableOffset, 4).getInt();
        if (groups < 0 || groups > 50_000_000) throw new IOException("Corrupt .nightmatic group table");
        ByteBuffer tb = src.buffer(tableOffset + 4, groups * 16);
        long[] offsets = new long[groups];
        int[] compLen = new int[groups], rawLen = new int[groups];
        for (int i = 0; i < groups; i++) { offsets[i] = tb.getLong(); compLen[i] = tb.getInt(); rawLen[i] = tb.getInt(); }

        ArrayDeque<Future<Sec[]>> inflight = new ArrayDeque<>();
        int maxInFlight = Math.max(2, Env.threads * 2);
        int nextGroup = 0;
        long done = 0;
        int palSize = states.length;
        for (int g = 0; g < groups; g++) {
            while (nextGroup < groups && inflight.size() < maxInFlight) {
                final byte[] comp = src.read(offsets[nextGroup], compLen[nextGroup]);
                final int raw = rawLen[nextGroup];
                final int count = (int) Math.max(0, Math.min(group, totalSections - (long) nextGroup * group));
                inflight.add(Env.pool().submit(() -> decodeGroup(comp, raw, count, palSize)));
                nextGroup++;
            }
            Sec[] secs;
            try {
                secs = inflight.poll().get();
            } catch (Exception e) {
                for (Future<Sec[]> f : inflight) f.cancel(true);
                throw new IOException("Corrupt .nightmatic section group " + g, e);
            }
            long base = (long) g * group;
            for (int i = 0; i < secs.length; i++) {
                long idx = base + i;
                int sx = (int) (idx % secX), sz = (int) ((idx / secX) % secZ), sy = (int) (idx / ((long) secX * secZ));
                place(cb, secs[i], states, sx * 16 - offX, sy * 16 - offY, sz * 16 - offZ, sizeX, sizeY, sizeZ, min);
            }
            done += secs.length;
            if (progress != null) progress.update(done, totalSections);
        }

        // block entities and entities
        int xlen = src.buffer(extrasOffset, 4).getInt();
        if (xlen > 0) {
            LinCompoundTag x = Nbt.readGzip(new ByteArrayInputStream(src.read(extrasOffset + 4, xlen)));
            for (LinCompoundTag c : Nbt.getCompounds(x, "BlockEntities")) {
                int[] p = Nbt.getIntArray(c, "Pos");
                if (p == null || p.length < 3 || p[0] < 0 || p[1] < 0 || p[2] < 0 || p[0] >= sizeX || p[1] >= sizeY || p[2] >= sizeZ) continue;
                LinCompoundTag data = Convert.fixBlockEntity(Convert.without(Nbt.getCompound(c, "Data"), "x", "y", "z"), dv);
                BlockVector3 at = min.add(p[0], p[1], p[2]);
                BlockState st = cb.getBlock(at);
                try {
                    cb.setBlock(at, st.toBaseBlock(LazyReference.computed(data)));
                } catch (Exception ignored) {}
            }
            for (LinCompoundTag e : Nbt.getCompounds(x, "Entities")) Convert.addEntity(cb, e, min, dv);
        }
        if (unknown[0] > 0) Env.log.warning(unknown[0] + " unknown block state(s) in .nightmatic were replaced by air");
        return cb;
    }

    private static void place(Clipboard cb, Sec s, BlockState[] states, int bx, int by, int bz,
                              int sizeX, int sizeY, int sizeZ, BlockVector3 min) {
        // air is written too: FAWE pastes a spot that was never set as "leave the old block there"
        int x0 = Math.max(0, -bx), x1 = Math.min(16, sizeX - bx);
        int y0 = Math.max(0, -by), y1 = Math.min(16, sizeY - by);
        int z0 = Math.max(0, -bz), z1 = Math.min(16, sizeZ - bz);
        int mx = min.x(), my = min.y(), mz = min.z();
        if (s.bits == 0) {
            BlockState st = states[s.uniform];
            for (int ly = y0; ly < y1; ly++)
                for (int lz = z0; lz < z1; lz++)
                    for (int lx = x0; lx < x1; lx++) cb.setBlock(mx + bx + lx, my + by + ly, mz + bz + lz, st);
            return;
        }
        int[] ids = UNPACKED.get();
        s.unpack(ids);
        for (int ly = y0; ly < y1; ly++) {
            for (int lz = z0; lz < z1; lz++) {
                int row = (ly << 8) | (lz << 4);
                for (int lx = x0; lx < x1; lx++) {
                    cb.setBlock(mx + bx + lx, my + by + ly, mz + bz + lz, states[ids[row | lx]]);
                }
            }
        }
    }

    private static final ThreadLocal<int[]> UNPACKED = ThreadLocal.withInitial(() -> new int[4096]);

    /** One decoded 16^3 section (global palette ids). */
    static final class Sec {
        final int uniform, bits, per;
        final long mask;
        final int[] pal;
        final long[] data;

        Sec(int uniform) { this.uniform = uniform; bits = 0; per = 0; mask = 0; pal = null; data = null; }
        Sec(int[] pal, int bits, long[] data) {
            this.uniform = 0; this.pal = pal; this.bits = bits; this.per = 64 / bits; this.mask = (1L << bits) - 1; this.data = data;
        }

        /** All 4096 global ids, walking the packed words once. */
        void unpack(int[] out) {
            int i = 0;
            for (long word : data) {
                for (int k = 0; k < per && i < 4096; k++, i++) {
                    int v = (int) (word & mask);
                    out[i] = v < pal.length ? pal[v] : 0;
                    word >>>= bits;
                }
            }
        }

        int get(int i) {
            if (bits == 0) return uniform;
            int v = (int) ((data[i / per] >>> ((i % per) * bits)) & mask);
            return v < pal.length ? pal[v] : 0;
        }
    }

    static Sec[] decodeGroup(byte[] comp, int rawLen, int count, int palSize) throws IOException {
        byte[] raw = new byte[rawLen];
        Inflater inf = new Inflater(true);
        try {
            inf.setInput(comp);
            int n = 0;
            while (n < rawLen) {
                int c = inf.inflate(raw, n, rawLen - n);
                if (c == 0 && (inf.finished() || inf.needsInput())) break;
                n += c;
            }
        } catch (java.util.zip.DataFormatException e) {
            throw new IOException(e);
        } finally {
            inf.end();
        }
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(raw));
        Sec[] out = new Sec[count];
        for (int i = 0; i < count; i++) {
            int kind = d.readUnsignedByte();
            if (kind == 0) {
                int id = readVar(d);
                out[i] = new Sec(id < palSize ? id : 0);
                continue;
            }
            if (kind != 1) throw new IOException("Bad section kind " + kind);
            int n = readVar(d);
            if (n <= 0 || n > 4096) throw new IOException("Bad section palette size " + n);
            int[] pal = new int[n];
            for (int k = 0; k < n; k++) {
                int id = readVar(d);
                pal[k] = id < palSize ? id : 0;
            }
            int bits = d.readUnsignedByte();
            if (bits < 1 || bits > 16) throw new IOException("Bad section bits " + bits);
            int per = 64 / bits;
            long[] data = new long[(4096 + per - 1) / per];
            for (int k = 0; k < data.length; k++) data[k] = d.readLong();
            out[i] = new Sec(pal, bits, data);
        }
        return out;
    }

    static int readVar(DataInput in) throws IOException {
        int v = 0, shift = 0, b;
        do {
            b = in.readUnsignedByte();
            v |= (b & 0x7F) << shift;
            shift += 7;
            if (shift > 35) throw new IOException("VarInt too long");
        } while ((b & 0x80) != 0);
        return v;
    }
}
