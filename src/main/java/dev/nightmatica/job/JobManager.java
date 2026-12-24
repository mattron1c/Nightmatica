package dev.nightmatica.job;

import dev.nightmatica.NmConfig;
import dev.nightmatica.Nightmatica;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Runs all jobs inside a per-tick time budget, so saving or pasting never freezes the game. */
public final class JobManager {
    private JobManager() {}

    private static final List<Job> JOBS = new CopyOnWriteArrayList<>();
    private static final int HISTORY = 30;

    public static <T extends Job> T start(T job) {
        JOBS.add(0, job);
        while (JOBS.size() > HISTORY) {
            Job last = null;
            for (int i = JOBS.size() - 1; i >= 0; i--) if (JOBS.get(i).finished()) { last = JOBS.get(i); break; }
            if (last == null) break;
            JOBS.remove(last);
        }
        return job;
    }

    public static List<Job> all() { return JOBS; }

    public static void clearFinished() { JOBS.removeIf(Job::finished); }

    public static List<Job> active() {
        List<Job> l = new ArrayList<>();
        for (Job j : JOBS) if (!j.finished()) l.add(j);
        return l;
    }

    /** Jobs that are running or finished within the last {@code ms} milliseconds. */
    public static List<Job> recent(long ms) {
        long now = System.currentTimeMillis();
        List<Job> l = new ArrayList<>();
        for (Job j : JOBS) if (!j.finished() || now - j.finishedAt < ms) l.add(j);
        return l;
    }

    public static boolean busy(Class<? extends Job> type) {
        for (Job j : JOBS) if (!j.finished() && type.isInstance(j)) return true;
        return false;
    }

    public static void cancelAll() {
        for (Job j : JOBS) j.cancel();
    }

    public static void tick() {
        List<Job> act = active();
        if (act.isEmpty()) return;
        long budget = NmConfig.get().tickBudgetMs * 1_000_000L;
        long now = System.nanoTime();
        long share = Math.max(500_000L, budget / act.size());
        for (Job j : act) {
            long deadline = Math.min(now + budget, System.nanoTime() + share);
            try {
                j.tick(deadline);
            } catch (java.util.concurrent.CancellationException e) {
                j.cancel();
            } catch (Throwable t) {
                Nightmatica.LOG.error("Job '{}' crashed", j.title, t);
                try { j.onFail(); } catch (Throwable ignored) {}
                j.finish(Job.State.FAILED, "Error: " + t);
                Nightmatica.bad(j.title + " failed: " + t.getMessage());
            }
        }
    }
}
