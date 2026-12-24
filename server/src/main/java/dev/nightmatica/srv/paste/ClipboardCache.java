package dev.nightmatica.srv.paste;

import com.sk89q.worldedit.extent.clipboard.Clipboard;
import java.io.File;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Keeps recently pasted schematics decoded, so pasting the same file again (arena resets, map rotations,
 * repeated builds) skips reading and decoding it. Bounded by total volume and entry count, entries expire,
 * and a changed file on disk never matches (path, size and modified time are the key). A clipboard is only
 * closed once nothing is pasting from it.
 */
public final class ClipboardCache {

    private record Key(String path, long size, long modified) {
        static Key of(File file) {
            return new Key(file.getAbsolutePath(), file.length(), file.lastModified());
        }
    }

    private static final class Entry {
        final Clipboard clipboard;
        final long volume;
        long lastUse = System.currentTimeMillis();
        int borrowed;
        boolean evicted;

        Entry(Clipboard clipboard, long volume) {
            this.clipboard = clipboard;
            this.volume = volume;
        }
    }

    /** A clipboard to paste from; call {@link #release()} when done (closes it if it is not kept). */
    public final class Lease {
        private final Clipboard clipboard;
        private final Entry entry;
        private boolean released;
        public final boolean hit;

        private Lease(Clipboard clipboard, Entry entry, boolean hit) {
            this.clipboard = clipboard;
            this.entry = entry;
            this.hit = hit;
        }

        public Clipboard clipboard() {
            return clipboard;
        }

        public void release() {
            if (released) {
                return;
            }
            released = true;
            if (entry == null) {
                close(clipboard);
                return;
            }
            synchronized (ClipboardCache.this) {
                entry.borrowed--;
                if (entry.evicted && entry.borrowed <= 0) {
                    close(entry.clipboard);
                }
            }
        }
    }

    private final LinkedHashMap<Key, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private volatile long maxVolume;
    private volatile long maxEntryVolume;
    private volatile int maxEntries;
    private volatile long ttlMillis;
    private long volume;
    public long hits;
    public long misses;

    public void configure(long maxVolume, long maxEntryVolume, int maxEntries, long ttlMillis) {
        this.maxVolume = Math.max(0, maxVolume);
        this.maxEntryVolume = Math.max(0, maxEntryVolume);
        this.maxEntries = Math.max(0, maxEntries);
        this.ttlMillis = Math.max(1000, ttlMillis);
        synchronized (this) {
            trim();
        }
    }

    public interface Loader {
        Clipboard load(File file) throws Exception;
    }

    /** The cached clipboard for this file, or a fresh load (kept if it fits). */
    public Lease borrow(File file, Loader loader) throws Exception {
        Key key = Key.of(file);
        synchronized (this) {
            expire();
            Entry entry = entries.get(key);
            if (entry != null) {
                entry.borrowed++;
                entry.lastUse = System.currentTimeMillis();
                hits++;
                return new Lease(entry.clipboard, entry, true);
            }
            misses++;
        }
        Clipboard clipboard = loader.load(file);
        long size = clipboard.getRegion().getVolume();
        synchronized (this) {
            if (maxEntries > 0 && size <= maxEntryVolume && size <= maxVolume && !entries.containsKey(key)) {
                Entry entry = new Entry(clipboard, size);
                entry.borrowed = 1;
                entries.put(key, entry);
                volume += size;
                trim();
                if (!entry.evicted) {
                    return new Lease(clipboard, entry, false);
                }
                entry.borrowed--;
            }
        }
        return new Lease(clipboard, null, false);
    }

    private void expire() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<Key, Entry>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            Entry entry = it.next().getValue();
            if (now - entry.lastUse > ttlMillis) {
                it.remove();
                drop(entry);
            }
        }
    }

    /** Oldest first, until both limits hold. */
    private void trim() {
        Iterator<Map.Entry<Key, Entry>> it = entries.entrySet().iterator();
        while ((volume > maxVolume || entries.size() > maxEntries) && it.hasNext()) {
            Entry entry = it.next().getValue();
            it.remove();
            drop(entry);
        }
    }

    private void drop(Entry entry) {
        volume -= entry.volume;
        entry.evicted = true;
        if (entry.borrowed <= 0) {
            close(entry.clipboard);
        }
    }

    public synchronized void sweep() {
        expire();
    }

    public synchronized void clear() {
        for (Entry entry : entries.values()) {
            drop(entry);
        }
        entries.clear();
        volume = 0;
    }

    public synchronized String describe() {
        return entries.size() + " kept (" + String.format("%,d", volume) + " blocks of " + String.format("%,d", maxVolume)
                + "), " + hits + " hits, " + misses + " loads";
    }

    private static void close(Clipboard clipboard) {
        try {
            clipboard.close();
        } catch (Throwable ignored) {
            // FAWE frees disk/memory clipboards on close; nothing else to do if it fails.
        }
    }
}
