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
            List<net.minecraft.util.FormattedCharSequence> lines = f.split(net.minecraft.network.chat.Component.literal(t.text), maxW - 26);
            if (lines.size() > 3) lines = lines.subList(0, 3);
            int h = 10 + lines.size() * 10;
            int w = 0;
            for (var l : lines) w = Math.max(w, f.width(l));
            w += 26;
            int x = right - w + (int) ((1 - in) * 30);
            y -= h;
            float old = Ui.alpha;
            Ui.alpha *= a;
            Ui.shadow(g, x, y, w, h, 6, 0x66000000);
            Ui.round(g, x, y, w, h, 7, 0xF61C2130);
            Ui.roundOutline(g, x, y, w, h, 7, Theme.alpha(t.color, 0.55f));
            Ui.round(g, x + 6, y + 5, 3, h - 10, 1, t.color);
            int ty = y + 6;
            for (var l : lines) {
                int c = Ui.a(Theme.TEXT);
                if ((c >>> 24) > 8) g.drawString(f, l, x + 16, ty, c, false);
                ty += 10;
            }
            // progress line showing remaining time
            float life = 1 - age / (float) LIFE;
            Ui.rect(g, x + 8, y + h - 2, (int) ((w - 16) * life), 1, Theme.alpha(t.color, 0.6f));
            Ui.alpha = old;
            y -= 6;
        }
    }
}
