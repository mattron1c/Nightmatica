package dev.nightmatica.io;

import dev.nightmatica.compat.Nbts;
import dev.nightmatica.schematic.BlockPalette;
import dev.nightmatica.schematic.Clip;
import dev.nightmatica.schematic.ClipMeta;
import dev.nightmatica.schematic.Section;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.block.state.BlockState;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * .nightmatic - Nightmatica's own format, built for very large areas:
 * <ul>
 *   <li>blocks are stored per 16x16x16 section exactly like the in-memory clip (a uniform section
 *       such as all-air or all-stone costs ~2 bytes), bit-packed with a per-section palette;</li>
 *   <li>sections are deflated in independent groups, so saving AND loading use every CPU core;</li>
 *   <li>an uncompressed header (name, size, palette, preview) sits at the front, so the library can
 *       show info about a multi-GB file instantly;</li>
 *   <li>no single array has to fit in a Java array, so there is no 2 GB limit like .schem has.</li>
 * </ul>
 * FAWE and Litematica cannot open it directly - use Convert (or save both formats at once).
 *
 * <pre>
 * "NIGHTMTC" | int version | int headerLen | header NBT
 * group 0..n-1 (raw deflate)
 * table: int n, n x (long offset, int compLen, int rawLen)
 * extras: int len, gzip NBT {BlockEntities, Entities}
 * footer: long tableOffset, long extrasOffset, "NMTC_END"
 * </pre>
 */
public final class NightmaticFormat {
    private NightmaticFormat() {}

    private static final byte[] MAGIC = "NIGHTMTC".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final byte[] END = "NMTC_END".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    public static final int VERSION = 1;
    private static final int GROUP = 512;

    public static void write(Clip clip, Path file, Progress progress, ExecutorService pool, int level, int threads) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".part");
        ClipMeta m = clip.meta;
        List<BlockState> pal = clip.palette.snapshot();
        int total = clip.sections.length;
        int groups = (total + GROUP - 1) / GROUP;
        progress.begin("Writing .nightmatic", total);
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteArrayOutputStream hb = new ByteArrayOutputStream();
            DataOutputStream hd = new DataOutputStream(hb);
            hd.write(MAGIC);
            hd.writeInt(VERSION);
            byte[] header = headerBytes(clip, pal);
            hd.writeInt(header.length);
            hd.write(header);
            hd.flush();
            writeFully(ch, ByteBuffer.wrap(hb.toByteArray()));

            long[] offsets = new long[groups];
            int[] compLen = new int[groups];
            int[] rawLen = new int[groups];
            ArrayDeque<Future<byte[][]>> inflight = new ArrayDeque<>();
            int maxInFlight = Math.max(2, threads * 2);
            int next = 0, written = 0;
            final int lvl = level;
            while (written < groups) {
                while (next < groups && inflight.size() < maxInFlight) {
                    final int g = next++;
                    inflight.add(pool.submit(() -> encodeGroup(clip, g, lvl)));
                }
                byte[][] res;
                try {
                    res = inflight.poll().get();
                } catch (Exception e) {
                    throw new IOException("Compression failed", e);
                }
                offsets[written] = ch.position();
                compLen[written] = res[0].length;
                rawLen[written] = ByteBuffer.wrap(res[1]).getInt();
                writeFully(ch, ByteBuffer.wrap(res[0]));
                written++;
                progress.set(Math.min(total, (long) written * GROUP));
            }

            long tableOffset = ch.position();
            ByteBuffer tb = ByteBuffer.allocate(4 + groups * 16);
            tb.putInt(groups);
            for (int i = 0; i < groups; i++) tb.putLong(offsets[i]).putInt(compLen[i]).putInt(rawLen[i]);
            tb.flip();
            writeFully(ch, tb);

            long extrasOffset = ch.position();
            byte[] extras = extrasBytes(clip);
            ByteBuffer eb = ByteBuffer.allocate(4 + extras.length);
            eb.putInt(extras.length).put(extras).flip();
            writeFully(ch, eb);

            ByteBuffer fb = ByteBuffer.allocate(24);
            fb.putLong(tableOffset).putLong(extrasOffset).put(END).flip();
            writeFully(ch, fb);
        }
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static void writeFully(FileChannel ch, ByteBuffer b) throws IOException {
        while (b.hasRemaining()) ch.write(b);
    }

    private static byte[][] encodeGroup(Clip clip, int g, int level) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(64 * 1024);
        DataOutputStream d = new DataOutputStream(bo);
        int end = Math.min(clip.sections.length, (g + 1) * GROUP);
        for (int i = g * GROUP; i < end; i++) {
            Section s = clip.sections[i];
            (s == null ? Section.AIR : s).write(d);
        }
        d.flush();
        byte[] raw = bo.toByteArray();
        Deflater def = new Deflater(level, true);
        try {
            def.setInput(raw);
            def.finish();
            byte[] out = new byte[Math.max(256, raw.length / 3)];
            int n = 0;
            while (!def.finished()) {
                if (n == out.length) out = java.util.Arrays.copyOf(out, out.length * 2);
                n += def.deflate(out, n, out.length - n);
            }
            return new byte[][]{java.util.Arrays.copyOf(out, n), ByteBuffer.allocate(4).putInt(raw.length).array()};
        } finally {
            def.end();
        }
    }

    private static byte[] headerBytes(Clip clip, List<BlockState> pal) throws IOException {
        ClipMeta m = clip.meta;
        CompoundTag h = new CompoundTag();
        h.putString("Name", m.name);
        h.putString("Author", m.author);
        h.putString("Description", m.description == null ? "" : m.description);
        h.putLong("Created", m.created);
        h.putLong("Modified", m.modified);
        h.putInt("DataVersion", StateCodec.currentDataVersion());
        h.putString("Dimension", m.dimension == null ? "" : m.dimension);
        h.putBoolean("HasOrigin", m.hasOrigin);
        h.put("Origin", new IntArrayTag(new int[]{m.originX, m.originY, m.originZ}));
        h.put("Size", new IntArrayTag(new int[]{clip.sizeX, clip.sizeY, clip.sizeZ}));
        h.put("Off", new IntArrayTag(new int[]{clip.offX, clip.offY, clip.offZ}));
        h.putLong("NonAir", m.nonAir);
        h.putLong("Missing", m.missingSections);
        h.putInt("BlockEntities", clip.blockEntities.size());
        h.putInt("Entities", clip.entities.size());
        h.putInt("Group", GROUP);
        h.putString("Writer", dev.nightmatica.FileUpgrade.WRITER);
        ListTag p = new ListTag();
        for (BlockState s : pal) p.add(StringTag.valueOf(StateCodec.serialize(s)));
        h.put("Palette", p);
        if (m.preview != null) {
            h.put("Preview", new IntArrayTag(m.preview));
            h.putInt("PreviewW", m.previewW);
            h.putInt("PreviewH", m.previewH);
        }
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (DataOutputStream d = new DataOutputStream(bo)) {
            NbtIo.write(h, d);
        }
        return bo.toByteArray();
    }

    private static byte[] extrasBytes(Clip clip) throws IOException {
        CompoundTag t = new CompoundTag();
        ListTag bes = new ListTag();
        for (Long2ObjectMap.Entry<CompoundTag> e : clip.blockEntities.long2ObjectEntrySet()) {
            long k = e.getLongKey();
            CompoundTag c = new CompoundTag();
            c.put("Pos", new IntArrayTag(new int[]{Clip.keyX(k), Clip.keyY(k), Clip.keyZ(k)}));
            c.put("Data", e.getValue());
            bes.add(c);
        }
        t.put("BlockEntities", bes);
        ListTag ents = new ListTag();
        ents.addAll(clip.entities);
        t.put("Entities", ents);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        NbtIo.writeCompressed(t, bo);
        return bo.toByteArray();
    }

    // ------------------------------------------------------------------ reading

    /** Header only: name, size, palette, preview. Reads a few KB no matter how large the file is. */
    public static Header readHeader(Path file) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file), 1 << 16))) {
            byte[] mg = new byte[8];
            in.readFully(mg);
            if (!java.util.Arrays.equals(mg, MAGIC)) throw new IOException("Not a .nightmatic file");
            int v = in.readInt();
            if (v > VERSION) throw new IOException("This .nightmatic was written by a newer Nightmatica (format " + v + ")");
            int len = in.readInt();
            byte[] hb = new byte[len];
            in.readFully(hb);
            CompoundTag h = NbtIo.read(new DataInputStream(new ByteArrayInputStream(hb)), NbtAccounter.unlimitedHeap());
            return new Header(h, 16 + len);
        }
    }

    public record Header(CompoundTag tag, long bodyStart) {
        public int[] size() { return Nbts.getIntArray(tag, "Size", new int[]{1, 1, 1}); }
        public ClipMeta meta() {
            ClipMeta m = new ClipMeta();
            m.name = Nbts.getStringOr(tag, "Name", "");
            m.author = Nbts.getStringOr(tag, "Author", "");
            m.description = Nbts.getStringOr(tag, "Description", "");
            m.created = Nbts.getLongOr(tag, "Created", 0);
            m.modified = Nbts.getLongOr(tag, "Modified", m.created);
            m.dataVersion = Nbts.getIntOr(tag, "DataVersion", 0);
            m.dimension = Nbts.getStringOr(tag, "Dimension", "");
            m.hasOrigin = Nbts.getBooleanOr(tag, "HasOrigin", false);
            int[] o = Nbts.getIntArray(tag, "Origin", new int[3]);
            m.originX = o[0]; m.originY = o[1]; m.originZ = o[2];
            m.nonAir = Nbts.getLongOr(tag, "NonAir", -1);
            m.missingSections = Nbts.getLongOr(tag, "Missing", 0);
            m.preview = Nbts.getIntArray(tag, "Preview", null);
            m.previewW = Nbts.getIntOr(tag, "PreviewW", 0);
            m.previewH = Nbts.getIntOr(tag, "PreviewH", 0);
            m.sourceFormat = "nightmatic";
            return m;
        }
    }

    public static Clip read(Path file, Progress progress, ExecutorService pool, int threads) throws IOException {
        Header header = readHeader(file);
        CompoundTag h = header.tag();
        int dataVersion = Nbts.getIntOr(h, "DataVersion", 0);
        int[] size = Nbts.getIntArray(h, "Size", null);
        if (size == null || size.length < 3) throw new IOException("Missing size");
        int[] off = Nbts.getIntArray(h, "Off", new int[3]);
        List<BlockState> states = new ArrayList<>();
        for (Tag t : Nbts.getListOrEmpty(h, "Palette")) states.add(StateCodec.parse(Nbts.asString(t, "minecraft:air"), dataVersion));
        // Keep the file's ids (sections reference them); BlockPalette.ofRaw does not de-duplicate.
        Clip clip = new Clip(size[0], size[1], size[2], off[0], off[1], off[2], BlockPalette.ofRaw(states));
        clip.meta = header.meta();
        int group = Nbts.getIntOr(h, "Group", GROUP);

        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            long fileSize = ch.size();
            ByteBuffer fb = ByteBuffer.allocate(24);
            ch.read(fb, fileSize - 24);
            fb.flip();
            long tableOffset = fb.getLong(), extrasOffset = fb.getLong();
            byte[] end = new byte[8];
            fb.get(end);
            if (!java.util.Arrays.equals(end, END)) throw new IOException("Truncated .nightmatic file (no footer)");
            ByteBuffer cnt = ByteBuffer.allocate(4);
            ch.read(cnt, tableOffset);
            cnt.flip();
            int groups = cnt.getInt();
            ByteBuffer tb = ByteBuffer.allocate(groups * 16);
            readFully(ch, tb, tableOffset + 4);
            tb.flip();
            long[] offsets = new long[groups];
            int[] compLen = new int[groups], rawLen = new int[groups];
            for (int i = 0; i < groups; i++) { offsets[i] = tb.getLong(); compLen[i] = tb.getInt(); rawLen[i] = tb.getInt(); }

            progress.begin("Loading sections", clip.sections.length);
            ArrayDeque<Future<Integer>> inflight = new ArrayDeque<>();
            int maxInFlight = Math.max(2, threads * 2);
            int done = 0;
            for (int g = 0; g < groups; g++) {
                ByteBuffer cb = ByteBuffer.allocate(compLen[g]);
                readFully(ch, cb, offsets[g]);
                final byte[] comp = cb.array();
                final int raw = rawLen[g], gi = g;
                inflight.add(pool.submit(() -> decodeGroup(clip, gi, group, comp, raw)));
                while (inflight.size() >= maxInFlight) done += join(inflight.poll());
                progress.set(done);
            }
            while (!inflight.isEmpty()) done += join(inflight.poll());

            ByteBuffer lb = ByteBuffer.allocate(4);
            ch.read(lb, extrasOffset);
            lb.flip();
            ByteBuffer xb = ByteBuffer.allocate(lb.getInt());
            readFully(ch, xb, extrasOffset + 4);
            CompoundTag x = NbtIo.readCompressed(new ByteArrayInputStream(xb.array()), NbtAccounter.unlimitedHeap());
            for (Tag t : Nbts.getListOrEmpty(x, "BlockEntities")) {
                if (!(t instanceof CompoundTag c)) continue;
                int[] p = Nbts.getIntArray(c, "Pos", null);
                if (p == null || p.length < 3) continue;
                clip.blockEntities.put(Clip.key(p[0], p[1], p[2]), StateCodec.fixBlockEntity(Nbts.getCompoundOrEmpty(c, "Data"), dataVersion));
            }
            for (Tag t : Nbts.getListOrEmpty(x, "Entities"))
                if (t instanceof CompoundTag c) clip.entities.add(EntityFix.normalize(StateCodec.fixEntity(c, dataVersion), clip.sizeX, clip.sizeY, clip.sizeZ));
        }
        return clip;
    }

    private static int join(Future<Integer> f) throws IOException {
        try {
            return f.get();
        } catch (Exception e) {
            throw new IOException("Corrupt .nightmatic section group", e);
        }
    }

    private static void readFully(FileChannel ch, ByteBuffer b, long pos) throws IOException {
        while (b.hasRemaining()) {
            int n = ch.read(b, pos);
            if (n < 0) throw new EOFException();
            pos += n;
        }
    }

    private static int decodeGroup(Clip clip, int g, int group, byte[] comp, int rawLen) throws Exception {
        Inflater inf = new Inflater(true);
        byte[] raw = new byte[rawLen];
        try {
            inf.setInput(comp);
            int n = 0;
            while (n < rawLen) {
                int c = inf.inflate(raw, n, rawLen - n);
                if (c == 0 && (inf.finished() || inf.needsInput())) break;
                n += c;
            }
        } finally {
            inf.end();
        }
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(raw));
        int start = g * group, end = Math.min(clip.sections.length, start + group);
        int palSize = clip.palette.size();
        for (int i = start; i < end; i++) {
            Section s = Section.read(in);
            if (s.isUniform() ? s.uniformId() >= palSize : maxOf(s.palette()) >= palSize)
                throw new IOException("Section references unknown palette id");
            clip.sections[i] = s.isUniform() && s.uniformId() == 0 ? null : s;
        }
        return end - start;
    }

    private static int maxOf(int[] a) {
        int m = 0;
        for (int v : a) m = Math.max(m, v);
        return m;
    }
}
