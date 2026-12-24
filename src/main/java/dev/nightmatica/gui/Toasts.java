package dev.nightmatica.gui;

import dev.nightmatica.compat.Gfx;
import net.minecraft.client.gui.Font;

import java.util.ArrayList;
import java.util.List;

/** Little notifications drawn inside the menu (chat is hidden while a screen is open). */
public final class Toasts {
    private Toasts() {}

    private record Toast(String text, int color, long at) {}

    private static final List<Toast> LIST = new ArrayList<>();
    private static final long LIFE = 5200;

    public static void push(String text, int color) {
        if (text == null || text.isBlank()) return;
        LIST.add(new Toast(text, color, System.currentTimeMillis()));
        while (LIST.size() > 4) LIST.remove(0);
    }

    /** Draws stacked toasts growing upwards from (right, bottom). */
    public static void render(Gfx g, Font f, int right, int bottom, int maxW) {
        long now = System.currentTimeMillis();
        LIST.removeIf(t -> now - t.at > LIFE);
        int y = bottom;
        for (int i = LIST.size() - 1; i >= 0; i--) {
            Toast t = LIST.get(i);
            long age = now - t.at;
            float in = Ui.easeOutBack(age / 320f);
            float out = Ui.clamp01((LIFE - age) / 400f);
            float a = Math.min(Ui.clamp01(age / 200f), out);
            List<String> lines = Ui.wrap(t.text, maxW - 34, 3);
            int h = 12 + lines.size() * 10;
            int w = 0;
            for (String l : lines) w = Math.max(w, Ui.w(l));
            w += 36;
            int x = right - w + (int) ((1 - in) * 30);
            y -= h;
            float old = Ui.alpha;
            Ui.alpha *= a;
            Ui.sheet(g, x, y, w, h, Math.min(14, h / 2));
            int rgb = t.color & 0xFFFFFF;
            char icon = rgb == dev.nightmatica.Nightmatica.BAD || t.color == Theme.BAD ? '\u2715' : rgb == dev.nightmatica.Nightmatica.WARN ? '\u26a0' : rgb == dev.nightmatica.Nightmatica.GOOD || t.color == Theme.GOOD ? '\u2714' : '\u2726';
            Ui.icon(g, icon, x + 15, y + h / 2f, 11, t.color, 0);
            int ty = y + 7;
            for (String l : lines) { Ui.text(g, f, l, x + 27, ty, Theme.TEXT, false); ty += 10; }
            // progress line showing remaining time
            float life = 1 - age / (float) LIFE;
            Ui.rect(g, x + 14, y + h - 3, (int) ((w - 28) * life), 1, Theme.alpha(t.color, 0.6f));
            Ui.alpha = old;
            y -= 6;
        }
    }
}
