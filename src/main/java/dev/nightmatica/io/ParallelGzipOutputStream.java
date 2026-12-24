package dev.nightmatica.io;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * pigz-style gzip writer: input is cut into 512 KiB blocks that are deflated on worker threads and
 * stitched together with SYNC_FLUSH boundaries. The result is ONE ordinary gzip member, so any gzip
 * reader (FAWE, WorldEdit, vanilla NbtIo, Litematica) reads it like a file written by GZIPOutputStream.
 * At most {@code maxInFlight} blocks are queued, which bounds memory to a few MiB.
 */
public final class ParallelGzipOutputStream extends OutputStream {
    private static final int BLOCK = 512 * 1024;

    private final OutputStream out;
    private final ExecutorService pool;
    private final int level;
    private final int maxInFlight;
    private final CRC32 crc = new CRC32();
    private final ArrayDeque<Future<byte[]>> pending = new ArrayDeque<>();
    private byte[] buf = new byte[BLOCK];
    private int len;
    private long total;
    private boolean closed;

    public ParallelGzipOutputStream(OutputStream out, ExecutorService pool, int level, int threads) throws IOException {
        this.out = out;
        this.pool = pool;
        this.level = level;
        this.maxInFlight = Math.max(2, threads * 2);
        // gzip header: magic, deflate, no flags, mtime 0, xfl 0, OS unknown
        out.write(new byte[]{0x1f, (byte) 0x8b, 8, 0, 0, 0, 0, 0, 0, (byte) 0xff});
    }

    @Override
    public void write(int b) throws IOException {
        if (len == BLOCK) submit(false);
        buf[len++] = (byte) b;
    }

    @Override
    public void write(byte[] b, int off, int n) throws IOException {
        while (n > 0) {
            if (len == BLOCK) submit(false);
            int c = Math.min(n, BLOCK - len);
            System.arraycopy(b, off, buf, len, c);
            len += c;
            off += c;
            n -= c;
        }
    }

    private void submit(boolean last) throws IOException {
        final byte[] block = buf;
        final int blockLen = len;
        crc.update(block, 0, blockLen);
        total += blockLen;
        final int lvl = level;
        pending.add(pool.submit(() -> deflate(block, blockLen, lvl, last)));
        buf = new byte[BLOCK];
        len = 0;
        while (pending.size() >= maxInFlight) drainOne();
    }

    private static byte[] deflate(byte[] data, int n, int level, boolean last) {
        Deflater d = new Deflater(level, true);
        try {
            d.setInput(data, 0, n);
            if (last) d.finish();
            byte[] outBuf = new byte[Math.max(1024, n / 2 + 64)];
            int outLen = 0;
            while (true) {
                if (outLen == outBuf.length) outBuf = java.util.Arrays.copyOf(outBuf, outBuf.length * 2);
                int c = d.deflate(outBuf, outLen, outBuf.length - outLen, last ? Deflater.NO_FLUSH : Deflater.SYNC_FLUSH);
                outLen += c;
                if (last) {
                    if (d.finished()) break;
                } else if (outLen < outBuf.length) {
                    break; // documented SYNC_FLUSH contract: done once the output buffer was not filled
                }
            }
            return java.util.Arrays.copyOf(outBuf, outLen);
        } finally {
            d.end();
        }
    }

    private void drainOne() throws IOException {
        try {
            out.write(pending.poll().get());
        } catch (Exception e) {
            throw new IOException("Compression failed", e);
        }
    }

    @Override
    public void close() throws IOException {
        if (closed) return;
        closed = true;
        submit(true);
        while (!pending.isEmpty()) drainOne();
        long c = crc.getValue();
        int size = (int) total;
        out.write(new byte[]{(byte) c, (byte) (c >> 8), (byte) (c >> 16), (byte) (c >> 24),
                (byte) size, (byte) (size >> 8), (byte) (size >> 16), (byte) (size >> 24)});
        out.close();
    }
}
