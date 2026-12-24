package dev.nightmatica.gui;

import dev.nightmatica.compat.Gfx;
import dev.nightmatica.compat.MC;
import dev.nightmatica.NmConfig;
import dev.nightmatica.input.Wand;
import dev.nightmatica.job.Job;
import dev.nightmatica.job.JobManager;
import dev.nightmatica.selection.Selection;
import dev.nightmatica.util.Fmt;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;

import java.util.List;

/** Small overlay: selection size while holding the wand, and progress cards for running jobs. */
public final class Hud {
    private Hud() {}

    public static void render(Gfx g) {
        Minecraft mc = Minecraft.getInstance();
        if (MC.hideGui() || mc.player == null || !NmConfig.get().showHud) return;
        Font f = mc.font;
        Ui.frame();
        int left = 6;
        if (Wand.holding()) {
            String s = Selection.complete()
                    ? "☾ " + Fmt.dims(Selection.sizeX(), Selection.sizeY(), Selection.sizeZ()) + "  ·  " + Fmt.compact(Selection.volume()) + " blocks"
                    : "☾ Wand: left-click pos1, right-click pos2";
            int w = Ui.w(s) + 12;
            Ui.panel(g, 6, 6, w, 16, 1f);
            left = 26;
            Ui.text(g, f, s, 12, 10, Theme.TEXT, false);
        }
        String ghost = dev.nightmatica.render.Ghost.status();
        if (ghost != null) {
            Ui.panel(g, 6, left, Ui.w(ghost) + 12, 16, 1f);
            Ui.text(g, f, ghost, 12, left + 4, Theme.TEXT, false);
        }
        List<Job> jobs = JobManager.recent(6000);
        if (jobs.isEmpty()) return;
        int y = 6;
        int w = 190;
        int x = g.guiWidth() - w - 6;
        for (Job j : jobs.subList(0, Math.min(4, jobs.size()))) {
            float a = 1f;
            if (j.finished()) a = Math.max(0f, 1f - (System.currentTimeMillis() - j.finishedAt - 4000) / 2000f);
            if (a <= 0.02f) continue;
            Ui.panel(g, x, y, w, 34, a);
            int accent = switch (j.state()) {
                case DONE -> Theme.GOOD;
                case FAILED -> Theme.BAD;
                case CANCELLED -> Theme.MUTED;
                case WAITING -> Theme.WARN;
                default -> Theme.ACCENT;
            };
            Ui.text(g, f, Ui.clip(f, j.title, w - 50), x + 7, y + 5, Theme.alpha(Theme.TEXT, a), false);
            String pct = j.finished() ? (j.state() == Job.State.DONE ? "✔" : "✖") : Math.round(j.fraction() * 100) + "%";
            Ui.text(g, f, pct, x + w - 7 - Ui.w(pct), y + 5, Theme.alpha(accent, a), false);
            String line = j.finished() ? j.result() : j.stage() + (j.detail().isEmpty() ? "" : " · " + j.detail());
            long eta = j.etaMs();
            if (!j.finished() && eta > 0) line += " · " + Fmt.duration(eta) + " left";
            Ui.text(g, f, Ui.clip(f, line, w - 14), x + 7, y + 16, Theme.alpha(Theme.MUTED, a), false);
            Ui.bar(g, x + 7, y + 28, w - 14, 2, (float) j.fraction(), Theme.alpha(accent, a));
            y += 38;
        }
    }
}
