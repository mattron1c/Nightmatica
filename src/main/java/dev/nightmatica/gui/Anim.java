package dev.nightmatica.gui;

import dev.nightmatica.NmConfig;

/** Animation switches from Appearance settings. */
public final class Anim {
    private Anim() {}

    public static boolean enabled() { return NmConfig.get().animations; }

    public static float speed() { return Math.max(0.25f, Math.min(3f, NmConfig.get().animationSpeed)); }

    /** 0..1 progress of an animation that started at {@code startMs} and lasts {@code ms} (scaled by speed). */
    public static float progress(long startMs, float ms) {
        if (!enabled()) return 1f;
        return Ui.clamp01((System.currentTimeMillis() - startMs) / (ms / speed()));
    }
}
