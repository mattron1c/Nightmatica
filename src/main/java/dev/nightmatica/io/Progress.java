package dev.nightmatica.io;

/** Progress sink for long file operations. Implementations must be thread-safe (writers run off-thread). */
public interface Progress {
    Progress NONE = new Progress() {
        @Override public void begin(String stage, long total) {}
        @Override public void stage(String stage) {}
        @Override public void set(long done) {}
        @Override public boolean cancelled() { return false; }
    };

    /** New stage with a known amount of work. */
    void begin(String stage, long total);

    /** Renames the stage without resetting progress. */
    void stage(String stage);

    void set(long done);

    boolean cancelled();
}
