package dev.nightmatica.job;

import dev.nightmatica.io.Progress;

import java.util.concurrent.CancellationException;

/**
 * A long-running task. {@link #tick(long)} runs on the client thread and must return before the
 * deadline (System.nanoTime based), so a job of any size is cut into many small slices and the game
 * never freezes. Heavy work that does not touch the world is pushed to worker threads.
 */
public abstract class Job implements Progress {
    public enum State { RUNNING, WAITING, DONE, FAILED, CANCELLED }

    public final String title;
    public final long started = System.currentTimeMillis();
    public volatile long finishedAt;
    protected volatile String stage = "Starting";
    protected volatile String detail = "";
    protected volatile long done, total = 1;
    protected volatile State state = State.RUNNING;
    protected volatile String result = "";
    private volatile boolean cancelRequested;

    protected Job(String title) { this.title = title; }

    /** Main-thread slice. */
    public abstract void tick(long deadlineNanos);

    /** Extra cleanup on cancel (called on the client thread). */
    protected void onCancel() {}

    /** Extra cleanup when {@link #tick} threw (called on the client thread). */
    protected void onFail() {}

    public final void cancel() {
        if (finished()) return;
        cancelRequested = true;
        onCancel();
        finish(State.CANCELLED, "Cancelled");
    }

    protected final void finish(State s, String msg) {
        if (finished()) return;
        state = s;
        result = msg;
        finishedAt = System.currentTimeMillis();
        if (s != State.CANCELLED && finishedAt - started > 1500) chime(s == State.DONE);
    }

    /** Soft UI chime when a longer job ends (Settings → Notify when jobs finish). */
    private static void chime(boolean ok) {
        try {
            if (!dev.nightmatica.NmConfig.get().notifyDone) return;
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
            mc.execute(() -> mc.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                    ok ? net.minecraft.sounds.SoundEvents.NOTE_BLOCK_CHIME.value() : net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BASS.value(),
                    ok ? 1.5f : 0.7f, 0.6f)));
        } catch (Throwable ignored) {
            // headless self-tests have no Minecraft instance
        }
    }

    public boolean finished() { return state == State.DONE || state == State.FAILED || state == State.CANCELLED; }
    public State state() { return state; }
    public String stage() { return stage; }
    public String detail() { return detail; }
    public String result() { return result; }
    public long doneUnits() { return done; }
    public long totalUnits() { return total; }

    public double fraction() {
        if (state == State.DONE) return 1;
        long t = total;
        return t <= 0 ? 0 : Math.max(0, Math.min(1, done / (double) t));
    }

    public long elapsedMs() { return (finishedAt > 0 ? finishedAt : System.currentTimeMillis()) - started; }

    /** Rough remaining time from the current rate; -1 if unknown. */
    public long etaMs() {
        double f = fraction();
        long el = elapsedMs();
        if (f <= 0.01 || el < 1500 || finished()) return -1;
        return (long) (el / f - el);
    }

    // ---- Progress (thread-safe; workers report through here) ----

    @Override public void begin(String stage, long total) { this.stage = stage; this.total = Math.max(1, total); this.done = 0; checkCancel(); }
    @Override public void stage(String stage) { this.stage = stage; checkCancel(); }
    @Override public void set(long done) { this.done = done; checkCancel(); }
    @Override public boolean cancelled() { return cancelRequested; }

    protected void checkCancel() {
        if (cancelRequested) throw new CancellationException();
    }
}
