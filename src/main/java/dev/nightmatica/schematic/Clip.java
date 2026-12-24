package dev.nightmatica.schematic;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * In-memory schematic. Blocks live in a grid of {@link Section}s. The grid may start a few blocks
 * before the region (offX/offY/offZ, each 0..15) so that a capture can line its sections up with the
 * world's own chunk sections and convert each one independently - that is what lets a save be split
 * into thousands of tiny jobs and still end up as one file.
 *
 * All block-entity / entity coordinates are relative to the region's minimum corner.
 */
public final class Clip {
    public final int sizeX, sizeY, sizeZ;
    public final int offX, offY, offZ;
    public final int secX, secY, secZ;
    public final Section[] sections;
    public BlockPalette palette;
    public final Long2ObjectOpenHashMap<CompoundTag> blockEntities = new Long2ObjectOpenHashMap<>();
    public final List<CompoundTag> entities = new ArrayList<>();
    public ClipMeta meta = new ClipMeta();

    public Clip(int sizeX, int sizeY, int sizeZ, int offX, int offY, int offZ, BlockPalette palette) {
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0) throw new IllegalArgumentException("Empty region");
        if (sizeX > 65535 || sizeY > 65535 || sizeZ > 65535) throw new IllegalArgumentException("Region larger than 65535 on one axis");
        this.sizeX = sizeX; this.sizeY = sizeY; this.sizeZ = sizeZ;
        this.offX = offX; this.offY = offY; this.offZ = offZ;
        this.secX = (offX + sizeX + 15) >> 4;
        this.secY = (offY + sizeY + 15) >> 4;
        this.secZ = (offZ + sizeZ + 15) >> 4;
        long n = (long) secX * secY * secZ;
        if (n > Integer.MAX_VALUE - 8) throw new IllegalArgumentException("Region too large");
        this.sections = new Section[(int) n];
        this.palette = palette;
    }

    public long volume() { return (long) sizeX * sizeY * sizeZ; }

    public int sectionIndex(int sx, int sy, int sz) { return (sy * secZ + sz) * secX + sx; }

    public Section section(int sx, int sy, int sz) {
        Section s = sections[sectionIndex(sx, sy, sz)];
        return s == null ? Section.AIR : s;
    }

    public void setSection(int sx, int sy, int sz, Section s) { sections[sectionIndex(sx, sy, sz)] = s; }

    /** Global palette id at region-relative coordinates. */
    public int get(int x, int y, int z) {
        int gx = x + offX, gy = y + offY, gz = z + offZ;
        Section s = sections[((gy >> 4) * secZ + (gz >> 4)) * secX + (gx >> 4)];
        if (s == null) return 0;
        return s.get(((gy & 15) << 8) | ((gz & 15) << 4) | (gx & 15));
    }

    public BlockState state(int x, int y, int z) { return palette.get(get(x, y, z)); }

    public static long key(int x, int y, int z) {
        return ((long) (x & 0xFFFFFF) << 40) | ((long) (y & 0xFFFF) << 24) | (z & 0xFFFFFFL);
    }
    public static int keyX(long k) { return (int) (k >>> 40) & 0xFFFFFF; }
    public static int keyY(long k) { return (int) (k >>> 24) & 0xFFFF; }
    public static int keyZ(long k) { return (int) (k & 0xFFFFFF); }

    public long memoryBytes() {
        long m = sections.length * 8L;
        for (Section s : sections) if (s != null) m += s.memoryBytes();
        return m;
    }

    @FunctionalInterface
    public interface IdSink { void accept(int id) throws IOException; }

    /**
     * Streams every block in Y, then Z, then X order (the order .schem and .litematic both use).
     * Only one row of sections is decoded at a time, so memory stays flat no matter how big the clip is.
     */
    public void streamYZX(IdSink sink) throws IOException {
        int rowLen = secX * secZ;
        char[][] bufs = new char[rowLen][];
        int[] uni = new int[rowLen];
        boolean[] isUni = new boolean[rowLen];
        for (int sy = 0; sy < secY; sy++) {
            for (int i = 0; i < rowLen; i++) {
                Section s = sections[sy * rowLen + i];
                if (s == null) s = Section.AIR;
                if (s.isUniform()) {
                    isUni[i] = true;
                    uni[i] = s.uniformId();
                } else {
                    isUni[i] = false;
                    if (bufs[i] == null) bufs[i] = new char[Section.VOLUME];
                    s.unpackTo(bufs[i]);
                }
            }
            int yStart = Math.max(0, sy * 16 - offY), yEnd = Math.min(sizeY, sy * 16 + 16 - offY);
            for (int y = yStart; y < yEnd; y++) {
                int ly = ((y + offY) & 15) << 8;
                for (int z = 0; z < sizeZ; z++) {
                    int gz = z + offZ;
                    int rowBase = (gz >> 4) * secX;
                    int lz = (gz & 15) << 4;
                    for (int x = 0; x < sizeX; x++) {
                        int gx = x + offX;
                        int i = rowBase + (gx >> 4);
                        sink.accept(isUni[i] ? uni[i] : bufs[i][ly | lz | (gx & 15)]);
                    }
                }
            }
        }
    }

    /** Replaces the palette by only the states that are actually used (air stays id 0). */
    public void compactPalette() {
        int n = palette.size();
        boolean[] used = new boolean[n];
        used[0] = true;
        for (Section s : sections) {
            if (s == null) continue;
            if (s.isUniform()) used[s.uniformId()] = true;
            else for (int p : s.palette()) used[p] = true;
        }
        int[] remap = new int[n];
        List<BlockState> old = palette.snapshot();
        List<BlockState> fresh = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (used[i]) {
                remap[i] = fresh.size();
                fresh.add(old.get(i));
            }
        }
        if (fresh.size() == n) return;
        for (int i = 0; i < sections.length; i++) if (sections[i] != null) sections[i] = sections[i].remap(remap);
        palette = BlockPalette.ofRaw(fresh);
    }

    /** Count of non-air blocks (inside the region only). */
    public long countNonAir() {
        long[] h = histogram();
        long n = 0;
        for (int i = 0; i < h.length; i++) if (h[i] > 0 && !palette.get(i).isAir()) n += h[i];
        return n;
    }

    private static final ThreadLocal<char[]> UNPACK = ThreadLocal.withInitial(() -> new char[Section.VOLUME]);

    /**
     * How many blocks of each palette id the region holds. Sections are counted in parallel and
     * uniform / empty sections cost nothing, so this is fast even for hundreds of millions of blocks.
     */
    public long[] histogram() {
        int n = palette.size();
        int secs = sections.length;
        int chunks = Math.max(1, Math.min(64, secs / 256));
        return java.util.stream.IntStream.range(0, chunks).parallel().mapToObj(ci -> {
            long[] h = new long[n];
            int from = (int) ((long) secs * ci / chunks), to = (int) ((long) secs * (ci + 1) / chunks);
            for (int i = from; i < to; i++) {
                int sx = i % secX, sz = (i / secX) % secZ, sy = i / (secX * secZ);
                int x0 = Math.max(0, offX - sx * 16), x1 = Math.min(16, offX + sizeX - sx * 16);
                int y0 = Math.max(0, offY - sy * 16), y1 = Math.min(16, offY + sizeY - sy * 16);
                int z0 = Math.max(0, offZ - sz * 16), z1 = Math.min(16, offZ + sizeZ - sz * 16);
                if (x1 <= x0 || y1 <= y0 || z1 <= z0) continue;
                long covered = (long) (x1 - x0) * (y1 - y0) * (z1 - z0);
                Section s = sections[i];
                if (s == null) { h[0] += covered; continue; }
                if (s.isUniform()) { h[s.uniformId()] += covered; continue; }
                char[] buf = UNPACK.get();
                s.unpackTo(buf);
                if (covered == Section.VOLUME) {
                    for (int k = 0; k < Section.VOLUME; k++) h[buf[k]]++;
                } else {
                    for (int y = y0; y < y1; y++) for (int z = z0; z < z1; z++) {
                        int b = (y << 8) | (z << 4);
                        for (int x = x0; x < x1; x++) h[buf[b | x]]++;
                    }
                }
            }
            return h;
        }).reduce(new long[n], (a, b) -> {
            long[] r = new long[n];
            for (int i = 0; i < n; i++) r[i] = a[i] + b[i];
            return r;
        });
    }

    /** Exact length of the YZX varint stream (.schem block data), without walking every block. */
    public long varintBytes() {
        long[] h = histogram();
        long n = 0;
        for (int i = 0; i < h.length; i++) n += h[i] * (i < 128 ? 1 : i < 16384 ? 2 : 3);
        return n;
    }

    /**
     * Writes every block id as a varint in Y, Z, X order straight into a byte buffer (much faster than
     * one stream call per block). {@code progress} gets the number of blocks written so far.
     */
    public void writeVarintsYZX(java.io.OutputStream out, java.util.function.LongConsumer progress) throws IOException {
        byte[] buf = new byte[1 << 17];
        int p = 0;
        long written = 0;
        int rowLen = secX * secZ;
        char[][] bufs = new char[rowLen][];
        int[] uni = new int[rowLen];
        boolean[] isUni = new boolean[rowLen];
        for (int sy = 0; sy < secY; sy++) {
            for (int i = 0; i < rowLen; i++) {
                Section s = sections[sy * rowLen + i];
                if (s == null) s = Section.AIR;
                if (s.isUniform()) {
                    isUni[i] = true;
                    uni[i] = s.uniformId();
                } else {
                    isUni[i] = false;
                    if (bufs[i] == null) bufs[i] = new char[Section.VOLUME];
                    s.unpackTo(bufs[i]);
                }
            }
            int yStart = Math.max(0, sy * 16 - offY), yEnd = Math.min(sizeY, sy * 16 + 16 - offY);
            for (int y = yStart; y < yEnd; y++) {
                int ly = ((y + offY) & 15) << 8;
                for (int z = 0; z < sizeZ; z++) {
                    int gz = z + offZ;
                    int rowBase = (gz >> 4) * secX;
                    int lz = ly | ((gz & 15) << 4);
                    if (p > buf.length - sizeX * 3 - 8) {
                        out.write(buf, 0, p);
                        p = 0;
                    }
                    if (sizeX * 3 + 8 > buf.length) buf = java.util.Arrays.copyOf(buf, sizeX * 3 + 8);
                    for (int x = 0; x < sizeX; x++) {
                        int gx = x + offX;
                        int i = rowBase + (gx >> 4);
                        int id = isUni[i] ? uni[i] : bufs[i][lz | (gx & 15)];
                        if (id < 128) buf[p++] = (byte) id;
                        else {
                            while ((id & ~0x7F) != 0) { buf[p++] = (byte) ((id & 0x7F) | 0x80); id >>>= 7; }
                            buf[p++] = (byte) id;
                        }
                    }
                    written += sizeX;
                }
                if (progress != null) progress.accept(written);
            }
        }
        if (p > 0) out.write(buf, 0, p);
    }

    /** Mutable builder used by file readers: sections are filled lazily, finished rows are packed right away. */
    public static final class Builder {
        private final Clip clip;
        private final char[][] open;
        private final int[] scratch = Section.newScratch();

        public Builder(Clip clip) {
            this.clip = clip;
            this.open = new char[clip.sections.length][];
        }

        public Clip clip() { return clip; }

        public void set(int x, int y, int z, int id) {
            int gx = x + clip.offX, gy = y + clip.offY, gz = z + clip.offZ;
            int si = ((gy >> 4) * clip.secZ + (gz >> 4)) * clip.secX + (gx >> 4);
            char[] a = open[si];
            if (a == null) {
                if (id == 0) return;
                a = open[si] = new char[Section.VOLUME];
            }
            a[((gy & 15) << 8) | ((gz & 15) << 4) | (gx & 15)] = (char) id;
        }

        /** Packs every section in grid rows below {@code sy} (exclusive). */
        public void packRowsBelow(int sy) {
            int rowLen = clip.secX * clip.secZ;
            int end = Math.min(clip.sections.length, sy * rowLen);
            for (int i = 0; i < end; i++) {
                if (open[i] != null) {
                    clip.sections[i] = Section.pack(open[i], scratch);
                    open[i] = null;
                }
            }
        }

        public Clip build() {
            packRowsBelow(clip.secY);
            return clip;
        }
    }
}
