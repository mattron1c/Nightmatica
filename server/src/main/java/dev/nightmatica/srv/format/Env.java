package dev.nightmatica.srv.format;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/** Shared settings for the readers/writers (set by the plugin on enable). */
public final class Env {
    private Env() {}

    public static volatile Path tmpDir = Path.of(System.getProperty("java.io.tmpdir"), "fawe-night");
    public static volatile int threads = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
    public static volatile int compression = 6;
    public static volatile Logger log = Logger.getLogger("NightmaticaSRV");
    private static volatile ExecutorService pool;

    public static synchronized ExecutorService pool() {
        if (pool == null || pool.isShutdown()) {
            AtomicInteger n = new AtomicInteger();
            pool = Executors.newFixedThreadPool(threads, r -> {
                Thread t = new Thread(r, "NightmaticaSRV-IO-" + n.incrementAndGet());
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });
        }
        return pool;
    }

    public static synchronized void shutdown() {
        if (pool != null) pool.shutdownNow();
        pool = null;
    }
}
