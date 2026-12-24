package dev.nightmatica.net;

import dev.nightmatica.Nightmatica;
import dev.nightmatica.job.Job;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Future;
import java.util.zip.CRC32;

/**
 * Uploads a schematic to FAWE-Night (skipped when the server already has an identical copy) and lets the
 * server store, load or paste it. Sending is windowed - at most 12 chunks per tick and 48 un-acked - so
 * it stays far below Paper's packet limits and never kicks the player.
 */
public final class ServerJob extends Job {
    public record Params(String world, int x, int y, int z, int rot, int mirror, int flags) {}

    private static long nextId = System.nanoTime();

    private final long id = ++nextId;
    private final Path file;
    private final int action;
    private final Params params;
    private enum Step { HASH, QUERY, WAIT_READY, SEND, WAIT_DONE }
    private Step step = Step.HASH;
    private Future<long[]> hash;
    private long size, crc;
    private RandomAccessFile raf;
    private int sentSeq, ackSeq = -1, chunks;
    private long lastHeard = System.currentTimeMillis();
    private volatile String serverText = "";

    public ServerJob(String title, Path file, int action, Params params) {
        super(title);
        this.file = file;
        this.action = action;
        this.params = params == null ? new Params("", 0, 0, 0, 0, 0, 0) : params;
        NightNet.JOBS.put(id, this);
    }

    @Override
    public void tick(long deadline) {
        if (finished()) return;
        if (!NightNet.available()) { fail("Left the server / NightmaticaSRV is gone"); return; }
        if (step != Step.HASH && step != Step.SEND && System.currentTimeMillis() - lastHeard > 120_000) {
            fail("The server stopped answering");
            return;
        }
        switch (step) {
            case HASH -> {
                if (hash == null) {
                    stage = "Checking file";
                    hash = Nightmatica.pool().submit(() -> {
                        CRC32 c = new CRC32();
                        byte[] buf = new byte[1 << 16];
                        long n = 0;
                        try (InputStream in = Files.newInputStream(file)) {
                            int r;
                            while ((r = in.read(buf)) > 0) { c.update(buf, 0, r); n += r; }
                        }
                        return new long[]{n, c.getValue()};
                    });
                }
                if (!hash.isDone()) return;
                try {
                    long[] r = hash.get();
                    size = r[0];
                    crc = r[1];
                } catch (Exception e) {
                    fail("Could not read " + file.getFileName() + ": " + e.getMessage());
                    return;
                }
                NightNet.Backend b = NightNet.backend();
                if (b != null && size > (long) b.maxUploadMB() << 20) {
                    fail("File is " + (size >> 20) + " MB; the server accepts up to " + b.maxUploadMB() + " MB");
                    return;
                }
                chunks = (int) ((size + NightNet.CHUNK - 1) / NightNet.CHUNK);
                total = Math.max(1, chunks);
                step = Step.QUERY;
                lastHeard = System.currentTimeMillis();
                stage = "Asking the server";
                NightNet.send(o -> {
                    o.writeByte(NightNet.C_QUERY);
                    o.writeLong(id);
                    o.writeUTF(file.getFileName().toString());
                    o.writeLong(size);
                    o.writeLong(crc);
                });
            }
            case SEND -> {
                int perTick = 12;
                while (perTick-- > 0 && sentSeq < chunks && sentSeq - ackSeq <= 48 && System.nanoTime() < deadline) {
                    int seq = sentSeq;
                    byte[] data;
                    try {
                        long pos = (long) seq * NightNet.CHUNK;
                        data = new byte[(int) Math.min(NightNet.CHUNK, size - pos)];
                        raf.seek(pos);
                        raf.readFully(data);
                    } catch (IOException e) {
                        fail("Read failed: " + e.getMessage());
                        return;
                    }
                    if (!NightNet.send(o -> { o.writeByte(NightNet.C_CHUNK); o.writeLong(id); o.writeInt(seq); o.write(data); })) {
                        fail("Connection error");
                        return;
                    }
                    sentSeq++;
                    done = sentSeq;
                }
                detail = (Math.min(size, (long) sentSeq * NightNet.CHUNK) >> 10) + " / " + (size >> 10) + " KB";
                if (sentSeq >= chunks) {
                    closeFile();
                    NightNet.send(o -> { o.writeByte(NightNet.C_END); o.writeLong(id); });
                    step = Step.WAIT_DONE;
                    lastHeard = System.currentTimeMillis();
                    stage = action == NightNet.ACT_PASTE ? "Server is pasting" : "Server is processing";
                }
            }
            default -> {}
        }
    }

    void onHave(boolean found, String serverName) {
        lastHeard = System.currentTimeMillis();
        if (step != Step.QUERY) return;
        if (found) {
            stage = "Already on the server";
            step = Step.WAIT_DONE;
            done = total;
            NightNet.send(o -> {
                o.writeByte(NightNet.C_PASTE_STORED);
                o.writeLong(id);
                o.writeUTF(serverName);
                o.writeByte(action);
                writeParams(o);
            });
            return;
        }
        try {
            raf = new RandomAccessFile(file.toFile(), "r");
        } catch (IOException e) {
            fail("Could not open " + file.getFileName());
            return;
        }
        step = Step.WAIT_READY;
        stage = "Uploading";
        NightNet.send(o -> {
            o.writeByte(NightNet.C_BEGIN);
            o.writeLong(id);
            o.writeUTF(file.getFileName().toString());
            o.writeLong(size);
            o.writeLong(crc);
            o.writeByte(action);
            writeParams(o);
        });
    }

    private void writeParams(java.io.DataOutputStream o) throws IOException {
        o.writeUTF(params.world());
        o.writeInt(params.x()); o.writeInt(params.y()); o.writeInt(params.z());
        o.writeByte(params.rot()); o.writeByte(params.mirror()); o.writeByte(params.flags());
    }

    void onAck(int seq) {
        lastHeard = System.currentTimeMillis();
        if (seq < 0) { if (step == Step.WAIT_READY) step = Step.SEND; return; }
        ackSeq = Math.max(ackSeq, seq);
    }

    void onProgress(float f, String text) {
        lastHeard = System.currentTimeMillis();
        serverText = text;
        if (step == Step.WAIT_DONE) {
            stage = text;
            done = (long) (f * total);
        }
    }

    void onDone(boolean ok, String msg) {
        NightNet.JOBS.remove(id);
        closeFile();
        if (ok) {
            if (action == NightNet.ACT_PASTE) NightNet.serverUndos++;
            finish(State.DONE, msg);
            Nightmatica.good("NightmaticaSRV: " + msg);
        } else fail(msg);
    }

    void lost() { fail("Disconnected"); }

    private void fail(String why) {
        NightNet.JOBS.remove(id);
        closeFile();
        if (finished()) return;
        finish(State.FAILED, why);
        Nightmatica.bad("NightmaticaSRV: " + why);
    }

    private void closeFile() {
        try { if (raf != null) raf.close(); } catch (IOException ignored) {}
        raf = null;
    }

    @Override
    protected void onCancel() {
        NightNet.JOBS.remove(id);
        closeFile();
        if (NightNet.available()) NightNet.send(o -> { o.writeByte(NightNet.C_CANCEL); o.writeLong(id); });
    }

    public String serverText() { return serverText; }
}
