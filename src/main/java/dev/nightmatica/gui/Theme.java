package dev.nightmatica.gui;

import dev.nightmatica.NmConfig;

/** Clear glass with one accent colour (picked in Appearance). */
public final class Theme {
    private Theme() {}

    public static final String[] ACCENT_NAMES = {"Midnight Blue", "Violet", "Aurora", "Rose", "Mint", "Amber", "Crimson", "Moonstone"};
    private static final int[][] ACCENTS = {
            {0xFF3D78FF, 0xFF7FB2FF},
            {0xFF8A5CFF, 0xFFB48CFF},
            {0xFF2BB5D8, 0xFF6FE3C8},
            {0xFFE2557E, 0xFFFF8FA8},
            {0xFF2FBF85, 0xFF7CE0A8},
            {0xFFE69A2E, 0xFFFFC46B},
            {0xFFD8323F, 0xFFFF7A6B},
            {0xFF7F8DB0, 0xFFD5DEF5},
    };

    // everything on the glass is see-through white, so it takes on the colours behind it
    /** Tint of the big panes; smaller panes on top start from the same colour. */
    public static final int PANEL = 0x780A0F20, VEIL = 0x5A0A0F20;
    /** Tint of windows that float above the page. */
    public static final int SHEET = 0x960C1124;
    public static final int CARD = 0x12FFFFFF, CARD_HI = 0x34FFFFFF;
    public static final int FIELD = 0x46000010, WELL = 0x50000010, TRACK = 0x3CFFFFFF;
    public static final int BORDER = 0x00FFFFFF, BORDER_HI = 0x50FFFFFF;
    public static final int TEXT = 0xFFFFFFFF, MUTED = 0xC4FFFFFF, DIM = 0x90FFFFFF;
    /** Cards drawn over the running game, where there is no glass picture to show. */
    public static final int HUD = 0xB4101528, HUD_EDGE = 0x3CFFFFFF;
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
