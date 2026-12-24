package dev.nightmatica.gui;

import dev.nightmatica.NmConfig;

/** Dark slate glass with one accent colour (picked in Appearance). */
public final class Theme {
    private Theme() {}

    public static final String[] ACCENT_NAMES = {"Midnight Blue", "Violet", "Aurora", "Rose", "Mint", "Amber"};
    private static final int[][] ACCENTS = {
            {0xFF3D63FF, 0xFF5C8DFF},
            {0xFF8A5CFF, 0xFFB48CFF},
            {0xFF2BB5D8, 0xFF6FE3C8},
            {0xFFE2557E, 0xFFFF8FA8},
            {0xFF2FBF85, 0xFF7CE0A8},
            {0xFFE69A2E, 0xFFFFC46B},
    };

    public static final int BG = 0xF0141821;
    public static final int SIDEBAR = 0xF8111520;
    public static final int PANEL = 0xF2181C27;
    public static final int PANEL_EDGE = 0xFF2A3142;
    public static final int CARD = 0xFF1F2431;
    public static final int CARD_HI = 0xFF272D3D;
    public static final int CARD_PRESS = 0xFF2E3548;
    public static final int FIELD = 0xFF151924;
    public static final int BORDER = 0xFF2C3345;
    public static final int BORDER_HI = 0xFF465170;
    public static final int TEXT = 0xFFE9EDF7;
    public static final int MUTED = 0xFF9BA5BA;
    public static final int DIM = 0xFF68728A;
    public static final int GOOD = 0xFF4FD49A;
    public static final int BAD = 0xFFFF5F7A;
    public static final int WARN = 0xFFFFC46B;

    /** Main accent and its lighter partner. Updated by {@link #apply()}. */
    public static int ACCENT = ACCENTS[0][0];
    public static int ACCENT2 = ACCENTS[0][1];

    public static void apply() {
        int i = Math.floorMod(NmConfig.get().accent, ACCENTS.length);
        ACCENT = ACCENTS[i][0];
        ACCENT2 = ACCENTS[i][1];
    }

    public static int accent(int i) { return ACCENTS[Math.floorMod(i, ACCENTS.length)][0]; }

    public static int alpha(int c, float a) {
        int base = (c >>> 24) & 0xFF;
        return ((int) (base * Math.max(0, Math.min(1, a))) << 24) | (c & 0xFFFFFF);
    }

    public static int withAlpha(int c, int a) { return (Math.max(0, Math.min(255, a)) << 24) | (c & 0xFFFFFF); }

    public static int lerp(int a, int b, float t) {
        t = Math.max(0, Math.min(1, t));
        int aa = (a >>> 24) & 255, ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int ba = (b >>> 24) & 255, br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return ((int) (aa + (ba - aa) * t) << 24) | ((int) (ar + (br - ar) * t) << 16) | ((int) (ag + (bg - ag) * t) << 8) | (int) (ab + (bb - ab) * t);
    }

    public static int brighten(int c, float t) { return lerp(c, (c & 0xFF000000) | 0xFFFFFF, t); }
}
