package dev.nightmatica.capture;

import net.minecraft.world.level.chunk.storage.RegionFileVersion;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.zip.Inflater;

/**
 * Read-only view of one region file (r.x.z.mca). Never locks or writes anything and may be used by many
 * threads at once: every read is positional, and the chunk's header entry is checked again afterwards, so
 * a chunk the game rewrote meanwhile is simply read once more.
 */
final class RegionReader implements Closeable {
    private final FileChannel ch;
    private final Path dir;
    private final int[] header = new int[1024];

    /** The region's file, or null when that region was never saved. */
    static RegionReader open(Path dir, int rx, int rz) throws IOException {
        Path f = dir.resolve("r." + rx + "." + rz + ".mca");
        if (!Files.isRegularFile(f) || Files.size(f) < 8192) return null;
        return new RegionReader(f, dir);
    }

    private RegionReader(Path f, Path dir) throws IOException {
        this.dir = dir;
        ch = FileChannel.open(f, StandardOpenOption.READ);
        ByteBuffer b = ByteBuffer.allocate(4096);
        if (!fully(b, 0)) { ch.close(); throw new IOException("Short region header " + f); }
        b.flip();
        b.asIntBuffer().get(header);
    }

    private static int slot(int cx, int cz) { return (cx & 31) | ((cz & 31) << 5); }

    /** Where the chunk sits in the file; reading in this order is what keeps hard disks fast too. */
    int offset(int cx, int cz) { return header[slot(cx, cz)] >>> 8; }

    private boolean fully(ByteBuffer b, long pos) throws IOException {
        while (b.hasRemaining()) {
            int n = ch.read(b, pos);
            if (n < 0) return false;
            pos += n;
        }
        return true;
    }

    private int entry(int slot) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(4);
        return fully(b, slot * 4L) ? b.flip().getInt() : 0;
    }

    /** Reusable per-thread buffers: chunk data is inflated thousands of times a second. */
    static final class Buffers {
        byte[] raw = new byte[1 << 16], out = new byte[1 << 19];
        final Inflater inflater = new Inflater();
    }

    static final ThreadLocal<Buffers> BUFFERS = ThreadLocal.withInitial(Buffers::new);

    /**
     * Uncompressed chunk NBT into {@code b.out}.
     * @return its length, or -1 when the chunk is not in this file
     */
    int read(int cx, int cz, Buffers b) throws IOException {
        int slot = slot(cx, cz);
        IOException last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            int e = entry(slot);
            if (e == 0) return -1;
            try {
                int n = readAt(e, cx, cz, b);
                if (entry(slot) == e) return n;
            } catch (IOException ex) {
                last = ex;
            }
        }
        throw last != null ? last : new IOException("Chunk " + cx + "," + cz + " keeps changing");
    }

    private int readAt(int e, int cx, int cz, Buffers b) throws IOException {
        long pos = (long) (e >>> 8) * 4096;
        int max = (e & 255) * 4096;
        if (b.raw.length < max) b.raw = new byte[max];
        // the last sector of a file may be short
        int avail = (int) Math.min(max, ch.size() - pos);
        if (avail < 5) throw new IOException("Truncated chunk");
        if (!fully(ByteBuffer.wrap(b.raw, 0, avail), pos)) throw new IOException("Truncated chunk");
        int len = ByteBuffer.wrap(b.raw, 0, 4).getInt() - 1;
        int type = b.raw[4] & 255;
        byte[] src = b.raw;
        int off = 5;
        if ((type & 128) != 0) { // too big for the region file: stored next to it
            src = Files.readAllBytes(dir.resolve("c." + cx + "." + cz + ".mcc"));
            off = 0;
            len = src.length;
            type &= 127;
        } else if (len < 0 || len > avail - 5) {
            throw new IOException("Bad chunk length " + len);
        }
        if (type == 2) return inflate(src, off, len, b);
        if (type == 3) {
            if (b.out.length < len) b.out = new byte[len];
            System.arraycopy(src, off, b.out, 0, len);
            return len;
        }
        RegionFileVersion v = RegionFileVersion.fromId(type);
        if (v == null) throw new IOException("Unknown chunk compression " + type);
        try (InputStream in = v.wrap(new ByteArrayInputStream(src, off, len))) {
            int n = 0;
            while (true) {
                if (n == b.out.length) b.out = java.util.Arrays.copyOf(b.out, n * 2);
                int r = in.read(b.out, n, b.out.length - n);
                if (r < 0) return n;
                n += r;
            }
        }
    }

    private static int inflate(byte[] src, int off, int len, Buffers b) throws IOException {
        Inflater inf = b.inflater;
        inf.reset();
        inf.setInput(src, off, len);
        int n = 0;
        try {
            while (!inf.finished()) {
                if (n == b.out.length) b.out = java.util.Arrays.copyOf(b.out, n * 2);
                int r = inf.inflate(b.out, n, b.out.length - n);
                if (r == 0 && (inf.needsInput() || inf.needsDictionary())) throw new IOException("Truncated chunk data");
                n += r;
            }
        } catch (java.util.zip.DataFormatException ex) {
            throw new IOException("Corrupt chunk data", ex);
        }
        return n;
    }

    @Override public void close() throws IOException { ch.close(); }
}
