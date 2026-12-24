package dev.nightmatica.job;

import dev.nightmatica.Nightmatica;

import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** A job whose whole body runs on the IO thread (loading, converting). The result is handed back on the client thread. */
public final class TaskJob<T> extends Job {
    public interface Body<T> { T run(TaskJob<T> job) throws Exception; }

    private final Future<?> future;
    private volatile T value;
    private volatile Throwable error;
    private volatile boolean ok;
    private final Consumer<T> onDone;

    public TaskJob(String title, Body<T> body, Consumer<T> onDone) {
        super(title);
        this.onDone = onDone;
        this.future = Nightmatica.io().submit(() -> {
            try {
                value = body.run(this);
                ok = true;
            } catch (Throwable t) {
                error = t;
            }
        });
    }

    public void detail(String d) { this.detail = d; }

    @Override
    public void tick(long deadline) {
        if (error != null) {
            if (error instanceof CancellationException) finish(State.CANCELLED, "Cancelled");
            else {
                Nightmatica.LOG.error("{} failed", title, error);
                finish(State.FAILED, "Error: " + error.getMessage());
                Nightmatica.bad(title + " failed: " + error.getMessage());
            }
        } else if (ok) {
            finish(State.DONE, result.isEmpty() ? "Done in " + dev.nightmatica.util.Fmt.duration(elapsedMs()) : result);
            if (onDone != null) onDone.accept(value);
        }
    }

    public void setResult(String r) { this.result = r; }

    @Override
    protected void onCancel() { future.cancel(false); }
}
