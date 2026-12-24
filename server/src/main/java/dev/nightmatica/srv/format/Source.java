package dev.nightmatica.srv.format;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Random-access bytes. FAWE hands formats an InputStream; .nightmatic needs its footer first, so a stream
 * is spooled - into memory when small, into a temp file when large - while files are read in place.
 */
public abstract class Source implements Closeable {
    public abstract long size();

    public abstract void read(long pos, byte[] dst, int off, int len) throws IOException;

    public byte[] read(long pos, int len) throws IOException {
        byte[] b = new byte[len];
        read(pos, b, 0, len);
        return b;
    }

    public ByteBuffer buffer(long pos, int len) throws IOException {
        return ByteBuffer.wrap(read(pos, len));
    }

    public static Source of(Path file) throws IOException {
        FileChannel ch = FileChannel.open(file, StandardOpenOption.READ);
        return new Source() {
            public long size() {
                try { return ch.size(); } catch (IOException e) { return 0; }
            }
            public void read(long pos, byte[] dst, int off, int len) throws IOException {
                ByteBuffer b = ByteBuffer.wrap(dst, off, len);
                while (b.hasRemaining()) {
                    int n = ch.read(b, pos);
                    if (n < 0) throw new EOFException();
                    pos += n;
                }
            }
            public void close() throws IOException { ch.close(); }
        };
    }

    private static final long MEMORY_LIMIT = 192L << 20;

    public static Source spool(InputStream in, Path tmpDir) throws IOException {
        if (in instanceof FileInputStream fis) {
            // positional reads on the stream's own channel: no copy at all
            FileChannel ch = fis.getChannel();
            if (ch.position() == 0) return new Source() {
                public long size() {
                    try { return ch.size(); } catch (IOException e) { return 0; }
                }
                public void read(long pos, byte[] dst, int off, int len) throws IOException {
                    ByteBuffer b = ByteBuffer.wrap(dst, off, len);
                    while (b.hasRemaining()) {
                        int n = ch.read(b, pos);
                        if (n < 0) throw new EOFException();
                        pos += n;
                    }
                }
                public void close() {}
            };
        }
        ByteArrayOutputStream mem = new ByteArrayOutputStream(1 << 20);
        byte[] buf = new byte[1 << 16];
        int r;
        while ((r = in.read(buf)) > 0) {
            mem.write(buf, 0, r);
            if (mem.size() > MEMORY_LIMIT) {
                Files.createDirectories(tmpDir);
                Path tmp = Files.createTempFile(tmpDir, "spool", ".bin");
                try (OutputStream o = new BufferedOutputStream(Files.newOutputStream(tmp), 1 << 20)) {
                    mem.writeTo(o);
                    mem = null;
                    in.transferTo(o);
                }
                Source f = of(tmp);
                return new Source() {
                    public long size() { return f.size(); }
                    public void read(long pos, byte[] dst, int off, int len) throws IOException { f.read(pos, dst, off, len); }
                    public void close() throws IOException {
                        f.close();
                        Files.deleteIfExists(tmp);
                    }
                };
            }
        }
        byte[] all = mem.toByteArray();
        return new Source() {
            public long size() { return all.length; }
            public void read(long pos, byte[] dst, int off, int len) throws IOException {
                if (pos < 0 || pos + len > all.length) throw new EOFException();
                System.arraycopy(all, (int) pos, dst, off, len);
            }
            public void close() {}
        };
    }
}
