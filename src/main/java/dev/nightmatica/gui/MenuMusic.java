package dev.nightmatica.gui;

import dev.nightmatica.compat.MC;
import dev.nightmatica.NmConfig;
import dev.nightmatica.Nightmatica;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;

/**
 * Soft ambient music while the menu is open. Fades in when the menu opens, fades out (instead of
 * cutting) when it closes, and moves on to the next track when one ends.
 */
public final class MenuMusic {
    private MenuMusic() {}

    public static final String[] TRACK_NAMES = {"Moonlit", "Drift"};
    private static final SoundEvent[] TRACKS = {
            SoundEvent.createVariableRangeEvent(MC.id("menu.night")),
            SoundEvent.createVariableRangeEvent(MC.id("menu.drift")),
    };

    private static Track current;
    private static boolean wanted;
    private static int nextTrack;
    private static int age;

    private static final class Track extends AbstractTickableSoundInstance {
        float level;
        final int index;

        Track(int index) {
            super(TRACKS[index], MC.uiSound(), SoundInstance.createUnseededRandom());
            this.index = index;
            this.looping = false;
            this.relative = true;
            this.attenuation = Attenuation.NONE;
            this.volume = 0.0001f;
        }

        @Override public boolean canStartSilent() { return true; }

        @Override
        public void tick() {
            NmConfig c = NmConfig.get();
            float target = wanted && c.music ? c.musicVolume : 0f;
            float step = target > level ? 1f / (20 * 2.5f) : 1f / (20 * 1.2f);
            if (Math.abs(target - level) <= step) level = target;
            else level += Math.signum(target - level) * step;
            volume = Math.max(0.0001f, level);
            if (target == 0 && level <= 0.0005f) stop();
        }
    }

    public static void open() {
        wanted = true;
        if (!NmConfig.get().music) return;
        Minecraft mc = Minecraft.getInstance();
        if (current == null || current.isStopped() || current.level <= 0.0005f && !mc.getSoundManager().isActive(current)) {
            start(pickFirst());
        }
        mc.getMusicManager().stopPlaying();
    }

    public static void close() { wanted = false; }

    /** Applies a settings change immediately (music toggled, track picked). */
    public static void restart() {
        Minecraft mc = Minecraft.getInstance();
        if (current != null) mc.getSoundManager().stop(current);
        current = null;
        if (wanted && NmConfig.get().music) start(pickFirst());
    }

    /** On to the next track. */
    public static void skip() {
        NmConfig c = NmConfig.get();
        int now = current == null ? nextTrack : current.index;
        if (c.musicTrack >= 0) c.musicTrack = (c.musicTrack + 1) % TRACKS.length;
        else nextTrack = (now + 1) % TRACKS.length;
        c.music = true;
        NmConfig.save();
        restart();
    }

    private static int pickFirst() {
        int pref = NmConfig.get().musicTrack;
        if (pref >= 0 && pref < TRACKS.length) return pref;
        return nextTrack;
    }

    private static void start(int i) {
        try {
            current = new Track(i);
            age = 0;
            nextTrack = (i + 1) % TRACKS.length;
            Minecraft.getInstance().getSoundManager().play(current);
        } catch (Throwable t) {
            Nightmatica.LOG.warn("Menu music failed to start", t);
            current = null;
        }
    }

    /** Client tick: chain the next track when one finishes. */
    public static void tick() {
        if (current == null || !wanted || !NmConfig.get().music) return;
        if (++age < 60) return;
        Minecraft mc = Minecraft.getInstance();
        if (!mc.getSoundManager().isActive(current)) {
            int pref = NmConfig.get().musicTrack;
            start(pref >= 0 && pref < TRACKS.length ? pref : nextTrack);
            current.level = 0.0f;
        }
    }

    public static boolean playing() { return current != null && !current.isStopped() && wanted && NmConfig.get().music; }

    public static String nowPlaying() { return current == null ? "" : TRACK_NAMES[current.index]; }
}
