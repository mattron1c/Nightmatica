package dev.nightmatica.gui;

import dev.nightmatica.compat.Gfx;
import dev.nightmatica.compat.NmScreen;
import dev.nightmatica.compat.MC;
import dev.nightmatica.compat.Tex;
import dev.nightmatica.Actions;
import dev.nightmatica.Library;
import dev.nightmatica.NmConfig;
import dev.nightmatica.Nightmatica;
import dev.nightmatica.capture.CaptureJob;
import dev.nightmatica.capture.ContainerMemory;
import dev.nightmatica.io.Formats;
import dev.nightmatica.job.Job;
import dev.nightmatica.job.JobManager;
import dev.nightmatica.paste.PasteJob;
import dev.nightmatica.paste.Placement;
import dev.nightmatica.paste.UndoStack;
import dev.nightmatica.paste.VerifyJob;
import dev.nightmatica.render.Ghost;
import dev.nightmatica.selection.Areas;
import dev.nightmatica.selection.Selection;
import dev.nightmatica.util.Cmd;
import dev.nightmatica.util.Fmt;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import com.mojang.blaze3d.platform.InputConstants;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The Nightmatica menu: sidebar navigation, a card-grid library, animated pages, ambient particles and
 * music. Sidebar, top bar, cards, dialogs and the context menu are drawn immediately (and hit-tested
 * from what was drawn last frame); toggles, sliders and text boxes are regular widgets.
 */
public final class NightScreen extends NmScreen {

    // ------------------------------------------------------------------ pages

    enum Page {
        HOME("Home", "Nightmatica", '⌂', 0), SELECTION("Selection", "The area you are working on", '⬚', 0), SAVE("Save", "Turn the area into a file", '⬇', 0),
        LIBRARY("Library", "All your schematics", '▦', 0), LITEMATICA("Litematica", "Files from Litematica", '◈', 0),
        PLACEMENT("Placement", "Position, preview and paste", '✥', 0), JOBS("Jobs", "What is running", '⚡', 0), TOOLS("Tools", "Clear, verify, convert, swap", '⚒', 0),
        APPEARANCE("Appearance", "Glass, colours and motion", '◐', 1), AUDIO("Audio", "Music and sounds", '♫', 1), SETTINGS("Settings", "Everything else", '⚙', 1);
        final String label, sub;
        final char icon;
        final int group;
        Page(String l, String s, char i, int g) { label = l; sub = s; icon = i; group = g; }
    }

    private static Page page;
    private static final ArrayDeque<Page> BACK = new ArrayDeque<>(), FORWARD = new ArrayDeque<>();

    // state kept while the game runs
    private static Library.Source source = Library.Source.NIGHTMATICA;
    private static int chip = 0; // 0 all, 1 favourites, 2.. formats
    private static String search = "";
    private static String saveName = "";
    private static int nudgeStep = 1;
    private static int batchFormat = 0;
    private static Library.Source batchSource = Library.Source.LITEMATICA;
    private static List<Actions.Material> materials;
    private static String materialsFor = "";

    private final Screen parent;
    private final Particles particles;
    private long opened = System.currentTimeMillis();
    private final long created = opened;
    private long closingAt;
    private long pageAt = System.currentTimeMillis();
    private boolean animateWidgets = true;
    private long lastFrame = System.nanoTime();
    private float dt;
    private int ticks;

    // layout
    private static final int DOCK = 36;
    private int dockX;
    private int px, py, pw, ph, cx, cy, cw, ch;
    private int headerH, musicW;

    // scrolling
    private float scroll, scrollTarget;
    private int contentH;
    private record Placed(AbstractWidget w, int baseY) {}
    private final List<Placed> placed = new ArrayList<>();
    private record Label(String text, int y, String sub) {}
    private final List<Label> labels = new ArrayList<>();

    // immediate-mode hit testing
    private record Hit(int x, int y, int w, int h, int layer, Runnable left, Runnable right) {}
    private final List<Hit> hits = new ArrayList<>();
    private final List<Hit> lastHits = new ArrayList<>();
    private final Map<String, Float> anims = new HashMap<>();
    private int mouseX, mouseY;
    private int layer;
    private int clipX0, clipY0, clipX1, clipY1;

    // glass
    private final Glass glass = new Glass();
    private Tex.Live live;
    private int[] swiz = new int[0];
    private float lightX = Float.NaN, lightY;
    /** Explanation of the widget under the mouse, shown as a small bubble. */
    static String tip;
    /** Milliseconds the glass took lately (for the developer test). */
    public static double glassMs;

    // dock: the marker is two drops, the second one follows late, so a jump pulls it long like liquid
    private final float[] dropA = {-1, 0}, dropB = {-1, 0};

    // library
    private List<Library.Entry> entries = new ArrayList<>();
    private Library.Entry selected;
    private float drawer;
    private String lastClickId = "";
    private long lastClickAt;
    private Widgets.Field searchField;

    // 3D preview
    private final ModelView drawerView = new ModelView(), bigView = new ModelView();
    private Library.Entry viewer;
    private long viewerAt;
    private ModelView dragging;
    private boolean forceModel;
    private int dvX, dvY, dvW, dvH;

    // extra animation state
    private long listAt = System.currentTimeMillis();
    private final Map<String, Long> hoverStart = new HashMap<>();
    private final Map<String, long[]> clickFx = new HashMap<>();
    private boolean litTab;
    private boolean inViewerOnly;

    // overlays
    private Modal modal;
    private CtxMenu menu;

    private static final class Modal {
        String title, body;
        Widgets.Field field;
        final List<String> labels = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        final List<Widgets.Style> styles = new ArrayList<>();
        final long at = System.currentTimeMillis();
        /** Set for the quick search and the block picker: a list that follows what is typed. */
        java.util.function.Function<String, List<Pick>> find;
        List<Pick> found = List.of();
        int at0, sel;
        Modal button(String label, Widgets.Style s, Runnable r) { labels.add(label); styles.add(s); actions.add(r); return this; }
    }

    private record Pick(char icon, String label, String sub, Runnable run) {}

    private static final class CtxMenu {
        final int x, y;
        final List<String> items = new ArrayList<>();
        final List<Runnable> actions = new ArrayList<>();
        final List<Integer> colors = new ArrayList<>();
        final long at = System.currentTimeMillis();
        CtxMenu(int x, int y) { this.x = x; this.y = y; }
        CtxMenu item(String s, int color, Runnable r) { items.add(s); colors.add(color); actions.add(r); return this; }
        CtxMenu sep() { items.add(null); colors.add(0); actions.add(null); return this; }
    }

    public NightScreen(Screen parent) {
        super("Nightmatica");
        this.parent = parent;
        NmConfig c = NmConfig.get();
        Theme.apply();
        if (page == null) {
            Page[] all = Page.values();
            page = c.rememberPage && c.lastPage >= 0 && c.lastPage < all.length ? all[c.lastPage] : Page.HOME;
        }
        particles = new Particles(c.particles ? c.particleCount : 0);
        MC.capture(glass::backdrop); // the frame on screen right now is what the glass bends
        MenuMusic.open();
        Library.invalidate();
        Library.syncLitematica(false);
        litTab = Library.litematicaTab();
        if (page == Page.LITEMATICA && !litTab) page = Page.LIBRARY;
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override
    public void onClose() {
        if (modal != null) { closeModal(); return; }
        if (viewer != null) { viewer = null; return; }
        if (menu != null) { menu = null; return; }
        if (closingAt == 0) {
            closingAt = System.currentTimeMillis();
            MenuMusic.close();
            NmConfig c = NmConfig.get();
            c.lastPage = page.ordinal();
            NmConfig.save();
            if (!Anim.enabled()) finishClose();
        }
    }

    private void finishClose() {
        MenuMusic.close();
        MC.setScreen(parent);
    }

    @Override
    public void removed() {
        MenuMusic.close();
        if (live != null) live.close();
        live = null;
        drawerView.close();
        bigView.close();
        super.removed();
    }

    // ------------------------------------------------------------------ navigation

    private void go(Page p) {
        if (p == page) return;
        BACK.push(page);
        while (BACK.size() > 30) BACK.removeLast();
        FORWARD.clear();
        switchTo(p);
    }

    private void switchTo(Page p) {
        page = p;
        pageAt = System.currentTimeMillis();
        scroll = scrollTarget = 0;
        animateWidgets = true;
        menu = null;
        selected = null;
        listAt = pageAt;
        rebuildWidgets();
    }

    private void back() { if (!BACK.isEmpty()) { FORWARD.push(page); switchTo(BACK.pop()); } }
    private void forward() { if (!FORWARD.isEmpty()) { BACK.push(page); switchTo(FORWARD.pop()); } }

    private void refresh() {
        animateWidgets = false;
        rebuildWidgets();
    }

    // ------------------------------------------------------------------ layout & widgets

    @Override
    protected void init() {
        Ui.frame();
        pw = Math.min(width - DOCK - 28, 780);
        ph = Math.min(height - 18, 440);
        dockX = (width - pw - DOCK - 9) / 2;
        px = dockX + DOCK + 9;
        py = (height - ph) / 2;
        cx = px + 16;
        cw = pw - 34;
        cy = py + 42;
        ch = ph - 52;
        musicW = pw > 540 ? 112 : 22;
        clearContent();
        placed.clear();
        labels.clear();
        headerH = 0;
        contentH = 0;

        searchField = new Widgets.Field(px + pw - 62 - musicW - 156, py + 11, 150, 20, "Search schematics…", search, "⌕", s -> { search = s; refilter(); });
        addWidget(searchField);

        switch (page) {
            case SELECTION -> initSelection();
            case SAVE -> initSave();
            case LIBRARY, LITEMATICA -> initLibrary();
            case PLACEMENT -> initPlacement();
            case APPEARANCE -> initAppearance();
            case AUDIO -> initAudio();
            case SETTINGS -> initSettings();
            default -> {}
        }
        if (modal != null && modal.field != null) addWidget(modal.field);
        long now = System.currentTimeMillis();
        int i = 0;
        for (Placed p : placed) {
            if (p.w instanceof Widgets.Base b) b.appearAt = animateWidgets && Anim.enabled() ? now + 40 + (long) (i++ * 14 / Anim.speed()) : now - 5000;
        }
        animateWidgets = false;
        applyScroll();
    }

    /** Adds a scrolling content widget. */
    private <T extends AbstractWidget> T add(T w) {
        addContent(w);
        int by = w instanceof Widgets.Field f ? f.boxY() : w.getY();
        placed.add(new Placed(w, by));
        contentH = Math.max(contentH, by + w.getHeight() - cy + 10);
        return w;
    }

    private Widgets.Button btn(int x, int y, int w, String label, Widgets.Style s, Runnable r) {
        return add(new Widgets.Button(x, y, w, 20, label, s, r));
    }

    private Widgets.Toggle toggle(int x, int y, int w, String label, BooleanSupplier g, Consumer<Boolean> s, String tip) {
        Widgets.Toggle t = add(new Widgets.Toggle(x, y, w, 20, label, g, v -> { s.accept(v); NmConfig.save(); }));
        if (tip != null) t.tip(tip);
        return t;
    }

    private void label(String text, int y) { labels.add(new Label(text, y, null)); contentH = Math.max(contentH, y - cy + 14); }
    private void label(String text, int y, String sub) { labels.add(new Label(text, y, sub)); contentH = Math.max(contentH, y - cy + 14); }

    private int viewTop() { return cy + headerH; }
    private int viewH() { return ch - headerH; }
    private int maxScroll() { return Math.max(0, contentH - viewH() + 8); }

    private void applyScroll() {
        int s = Math.round(scroll);
        int top = viewTop(), bottom = cy + ch;
        for (Placed p : placed) {
            int y = p.baseY - s;
            if (p.w instanceof Widgets.Field f) f.moveBox(f.boxX(), y);
            else p.w.setY(y);
            p.w.visible = y + p.w.getHeight() > top + 2 && y < bottom - 2;
        }
    }

    private static int stepIndex() {
        return switch (nudgeStep) { case 8 -> 1; case 16 -> 2; case 64 -> 3; default -> 0; };
    }

    // ------------------------------------------------------------------ Selection page

    private int selInfoY, areasY;
    private static String areaName = "";

    private void initSelection() {
        int y = cy + 6;
        selInfoY = y;
        y += 58;
        label("CORNERS", y);
        y += 14;
        int fw = Math.max(48, Math.min(70, (cw - 150) / 3 - 4));
        for (int k = 0; k < 2; k++) {
            final boolean first = k == 0;
            BlockPos p = first ? Selection.pos1 : Selection.pos2;
            int x = cx + 22;
            String[] axis = {"X", "Y", "Z"};
            for (int a = 0; a < 3; a++) {
                final int ax = a;
                String v = p == null ? "" : String.valueOf(a == 0 ? p.getX() : a == 1 ? p.getY() : p.getZ());
                Widgets.Field f = add(new Widgets.Field(x + a * (fw + 4), y, fw, 20, axis[a], v, s -> editPos(first, ax, s)));
                f.digitsOnly();
            }
            int bx = x + 3 * (fw + 4) + 2;
            btn(bx, y, 52, "Here", Widgets.Style.GHOST, () -> { setPos(first, minecraft.player.blockPosition()); refresh(); }).tip("Your feet");
            btn(bx + 56, y, 52, "Look", Widgets.Style.GHOST, () -> { dev.nightmatica.input.Keys.lookPos(first); refresh(); })
                    .tip("The block under your crosshair, up to " + NmConfig.get().wandRange + " blocks away");
            y += 26;
        }
        y += 4;
        int bw = (cw - 12) / 4;
        btn(cx, y, bw, "Full height", Widgets.Style.GHOST, () -> { Selection.fullHeight(); refresh(); }).tip("Stretch from the world bottom to the build limit");
        btn(cx + bw + 4, y, bw, "Snap to chunks", Widgets.Style.GHOST, () -> { Selection.snapChunks(); refresh(); });
        btn(cx + (bw + 4) * 2, y, bw, "Clear", Widgets.Style.DANGER, () -> { Selection.clear(); refresh(); });
        btn(cx + (bw + 4) * 3, y, bw, "Save this  →", Widgets.Style.PRIMARY, () -> go(Page.SAVE));
        y += 32;
        label("ADJUST", y, "+ grow a side · - shrink it · ⇢ move the whole box");
        y += 14;
        add(new Widgets.Cycle(cx, y, 150, 20, "Step", new String[]{"1", "8", "16", "64"}, NightScreen::stepIndex,
                i -> nudgeStep = new int[]{1, 8, 16, 64}[i]));
        y += 24;
        String[] names = {"Up", "Down", "North", "South", "East", "West"};
        Direction[] dirs = {Direction.UP, Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
        int colW = (cw - 8) / 3;
        int bw3 = (colW - 4) / 3;
        for (int i = 0; i < 6; i++) {
            final Direction d = dirs[i];
            String n = names[i].toLowerCase(Locale.ROOT);
            int x = cx + (i % 3) * (colW + 4);
            int yy = y + (i / 3) * 24;
            btn(x, yy, bw3, "+ " + names[i], Widgets.Style.GHOST, () -> Selection.expand(d, nudgeStep)).tip("Grow the " + n + " side");
            btn(x + bw3 + 2, yy, bw3, "- " + names[i], Widgets.Style.GHOST, () -> Selection.expand(d, -nudgeStep)).tip("Shrink the " + n + " side");
            btn(x + (bw3 + 2) * 2, yy, bw3, "⇢ " + names[i], Widgets.Style.GHOST, () -> Selection.shift(d, nudgeStep)).tip("Move the whole box " + n);
        }
        y += 54;
        label("SAVED AREAS", y, "remembered for this world or server");
        y += 14;
        add(new Widgets.Field(cx, y, cw - 116, 20, "Name for the current selection", areaName, "⚑", s -> areaName = s));
        btn(cx + cw - 110, y, 110, "✚ Save area", Widgets.Style.PRIMARY, () -> { if (Areas.save(areaName)) areaName = ""; refresh(); });
        areasY = y + 26;
        contentH = Math.max(contentH, areasY - cy + Math.max(1, Areas.here().size()) * 28 + 6);
    }

    private void setPos(boolean first, BlockPos p) {
        if (first) Selection.set1(p, false);
        else Selection.set2(p, false);
    }

    private void editPos(boolean first, int axis, String s) {
        if (s.isEmpty() || s.equals("-")) return;
        int v;
        try { v = Integer.parseInt(s); } catch (NumberFormatException e) { return; }
        BlockPos p = first ? Selection.pos1 : Selection.pos2;
        if (p == null) p = minecraft.player.blockPosition();
        p = new BlockPos(axis == 0 ? v : p.getX(), axis == 1 ? v : p.getY(), axis == 2 ? v : p.getZ());
        setPos(first, p);
    }

    private void renderSelection(Gfx g, int s) {
        int y = selInfoY - s;
        statCard(g, cx, y, cw, 50, "SELECTION", Selection.complete()
                ? Fmt.dims(Selection.sizeX(), Selection.sizeY(), Selection.sizeZ())
                : "Not set", Selection.complete()
                ? Fmt.num(Selection.volume()) + " blocks · " + Fmt.num(Selection.chunkCount()) + " chunks · " + Selection.dimension.replace("minecraft:", "")
                : "Wand: " + NmConfig.get().wandItem.replace("minecraft:", "") + " · left-click pos1, right-click pos2", Theme.ACCENT);
        int fy = selInfoY + 72 - s;
        Ui.circle(g, cx + 8, fy + 10, 7, 0xFFFF6B8A);
        Ui.textCentered(g, font, "1", cx + 8, fy + 6, 0xFFFFFFFF);
        Ui.circle(g, cx + 8, fy + 36, 7, 0xFF5C8DFF);
        Ui.textCentered(g, font, "2", cx + 8, fy + 32, 0xFFFFFFFF);
        y = areasY - s;
        List<Areas.Area> areas = Areas.here();
        if (areas.isEmpty()) Ui.text(g, font, "None yet. Handy for map rotations: save every map once and pick it here.", cx + 4, y + 5, Theme.MUTED, false);
        for (Areas.Area ar : areas) {
            if (y > cy + ch) break;
            boolean now = Selection.complete() && Selection.dimension.equals(ar.dimension) && Selection.min().equals(new BlockPos(ar.x1, ar.y1, ar.z1)) && Selection.max().equals(new BlockPos(ar.x2, ar.y2, ar.z2));
            float hv = anim("area" + ar.name, hot(cx, y, cw, 24) ? 1 : 0), sv = anim("areaS" + ar.name, now ? 1 : 0);
            Ui.card(g, cx, y, cw, 24, 12, Theme.lerp(Theme.CARD, Theme.CARD_HI, hv), Theme.alpha(Theme.ACCENT2, sv * 0.8f));
            Ui.text(g, font, "⚑", cx + 9, y + 8, Theme.lerp(Theme.MUTED, Theme.ACCENT2, sv), false);
            Ui.text(g, font, Ui.clip(font, ar.name, cw / 2 - 30), cx + 24, y + 8, Theme.TEXT, false);
            String d = Fmt.dims(ar.sizeX(), ar.sizeY(), ar.sizeZ()) + " · " + ar.dimension.replace("minecraft:", "").replace('_', ' ');
            Ui.text(g, font, Ui.clip(font, d, cw / 2 - 40), cx + cw - 34 - Math.min(cw / 2 - 40, Ui.w(d)), y + 8, Theme.DIM, false);
            hit(cx, y, cw - 28, 24, () -> { Widgets.clickSound(); Areas.select(ar); refresh(); });
            ibtn(g, "areaX" + ar.name, cx + cw - 25, y + 3, 18, 18, "✕", Widgets.Style.ICON, true, () -> {
                Modal m = new Modal();
                m.title = "Forget this area?";
                m.body = "\"" + ar.name + "\" is removed from the list. Nothing in the world changes.";
                m.button("Forget", Widgets.Style.DANGER, () -> { Areas.delete(ar); refresh(); });
                m.button("Cancel", Widgets.Style.GHOST, null);
                openModal(m);
            });
            y += 28;
        }
    }

    // ------------------------------------------------------------------ Save page

    private int saveFmtY, saveSummaryY;

    private void initSave() {
        NmConfig c = NmConfig.get();
        int y = cy + 6;
        if (saveName.isEmpty()) saveName = "area-" + new java.text.SimpleDateFormat("MMdd-HHmm").format(new java.util.Date());
        label("NAME", y);
        y += 14;
        add(new Widgets.Field(cx, y, cw - 128, 24, "Schematic name", saveName, "✎", s -> saveName = s));
        Job running = Actions.captureRunning();
        if (running == null) {
            add(new Widgets.Button(cx + cw - 122, y, 122, 24, "☾  Save now", Widgets.Style.PRIMARY, () -> {
                NmConfig.save();
                if (Actions.save(saveName, Actions.chosenFormats()) != null) {
                    saveName = "";
                    go(Page.JOBS);
                } else refresh();
            }));
        } else {
            add(new Widgets.Button(cx + cw - 122, y, 122, 24, "Finish now", Widgets.Style.PRIMARY, () -> { if (running instanceof CaptureJob cj) cj.finishNow(); }))
                    .tip("Stop waiting for unloaded chunks and write the file (missing chunks become air)");
        }
        y += 34;
        label("FORMATS", y, "pick any - all are written from one capture");
        y += 14;
        saveFmtY = y;
        y += 58;
        contentH = Math.max(contentH, y - cy);
        label("CAPTURE", y);
        y += 14;
        int half = (cw - 6) / 2;
        toggle(cx, y, half, "Block entities", () -> c.includeBlockEntities, v -> c.includeBlockEntities = v, "Chests, signs, banners, spawners, beds...");
        toggle(cx + half + 6, y, half, "Decorative entities", () -> c.includeEntities, v -> c.includeEntities = v, "Item frames, paintings, armor stands, minecarts, displays (no mobs)");
        y += 24;
        toggle(cx, y, half, "Container Memory", () -> c.containerMemory, v -> c.containerMemory = v,
                "On servers you only know what is inside a chest after opening it. Nightmatica remembers every container you open and saves its items.");
        toggle(cx + half + 6, y, half, "Wait for unloaded chunks", () -> c.waitForChunks, v -> c.waitForChunks = v,
                "On servers: keep the save open until every chunk was loaded. Off: save right away, unloaded chunks become air.");
        y += 24;
        toggle(cx, y, half, "Auto-Tour (OP)", () -> c.autoTour, v -> c.autoTour = v,
                "On servers: /tp you from one unloaded part of the area to the next until everything is captured.");
        toggle(cx + half + 6, y, half, "Return after tour", () -> c.tourReturn, v -> c.tourReturn = v, null);
        y += 24;
        add(new Widgets.Cycle(cx, y, half, 20, "Compression", new String[]{"Fast", "Balanced", "Small"}, () -> c.compression, i -> { c.compression = i; NmConfig.save(); }));
        toggle(cx + half + 6, y, half, "Write formats in parallel", () -> c.parallelWrites, v -> c.parallelWrites = v,
                "Writes .nightmatic, .schem and .litematic at the same time on separate threads.");
        y += 30;
        saveSummaryY = y;
        contentH = Math.max(contentH, y + 52 - cy);
    }

    private void renderSave(Gfx g, int s) {
        NmConfig c = NmConfig.get();
        int y = saveFmtY - s;
        int w = (cw - 12) / 3;
        Formats.Format[] fs = Formats.Format.values();
        String[] desc = {"Fastest & smallest · no size limit", "FAWE / WorldEdit · //schem load", "For Litematica"};
        for (int i = 0; i < 3; i++) {
            Formats.Format f = fs[i];
            boolean on = i == 0 ? c.saveNightmatic : i == 1 ? c.saveSchem : c.saveLitematic;
            int x = cx + i * (w + 6);
            String id = "fmt" + i;
            boolean hov = hot(x, y, w, 50);
            float h = anim(id, hov ? 1 : 0);
            float sel = anim(id + "s", on ? 1 : 0);
            Ui.shadow(g, x, y + 2, w, 50, 5, Theme.alpha(f.color, 0.15f * sel + 0.1f * h));
            Ui.card(g, x, y, w, 50, 14, Theme.lerp(Theme.CARD, Theme.CARD_HI, h), Theme.lerp(Theme.BORDER, f.color, Math.max(sel * 0.8f, h * 0.4f)));
            Ui.round(g, x + 8, y + 9, 10, 10, 5, Theme.lerp(Theme.TRACK, f.color, sel));
            if (sel > 0.05f) Ui.icon(g, '✔', x + 13, y + 14, 8, Theme.alpha(0xFF10131B, sel), 0);
            Ui.text(g, font, f.ext, x + 24, y + 10, Theme.lerp(Theme.MUTED, Theme.TEXT, sel), false);
            Ui.text(g, font, Ui.clip(font, desc[i], w - 16), x + 8, y + 30, Theme.DIM, false);
            final int fi = i;
            hit(x, y, w, 50, () -> {
                Widgets.clickSound();
                if (fi == 0) c.saveNightmatic = !c.saveNightmatic;
                else if (fi == 1) c.saveSchem = !c.saveSchem;
                else c.saveLitematic = !c.saveLitematic;
                NmConfig.save();
            });
        }
        // summary
        y = saveSummaryY - s;
        Ui.card(g, cx, y, cw, 46, 14, Theme.WELL, Theme.BORDER);
        if (!Selection.complete()) {
            Ui.text(g, font, "No selection yet - set pos1 and pos2 first (Selection page or the wand).", cx + 10, y + 9, Theme.WARN, false);
            return;
        }
        long vol = Selection.volume();
        Ui.text(g, font, Ui.clip(font, Fmt.dims(Selection.sizeX(), Selection.sizeY(), Selection.sizeZ()) + " = " + Fmt.num(vol) + " blocks in " + Fmt.num(Selection.chunkCount()) + " chunks", cw - 20),
                cx + 10, y + 8, Theme.TEXT, false);
        boolean sp = minecraft.getSingleplayerServer() != null;
        String how = sp ? "Singleplayer: reads the world directly - full chest contents, and chunks that are not loaded come straight from disk."
                : "Server: reads loaded chunks as you move; chests from Container Memory (" + ContainerMemory.size() + " remembered).";
        Ui.text(g, font, Ui.clip(font, how, cw - 20), cx + 10, y + 20, Theme.MUTED, false);
        boolean huge = vol > Integer.MAX_VALUE - 64L;
        String fmt = huge ? "Over 2.1 billion blocks: only .nightmatic can hold this - other formats are skipped."
                : "Estimated memory while saving: ~" + Fmt.bytes(Math.max(1 << 20, vol / 24)) + " · " + c.threads() + " worker threads";
        Ui.text(g, font, Ui.clip(font, fmt, cw - 20), cx + 10, y + 32, huge ? Theme.WARN : Theme.DIM, false);
    }

    // ------------------------------------------------------------------ Library page

    private static boolean isLib(Page p) { return p == Page.LIBRARY || p == Page.LITEMATICA; }

    private Library.Source curSource() { return page == Page.LITEMATICA ? Library.Source.LITEMATICA : source; }

    private void initLibrary() {
        headerH = page == Page.LITEMATICA ? 86 : 30;
        filter();
    }

    /** Re-filter and replay the card entrance animation. */
    private void refilter() {
        listAt = System.currentTimeMillis();
        filter();
    }

    private void filter() {
        List<Library.Entry> all = new ArrayList<>(Library.scanCached(curSource()));
        String q = search.toLowerCase(Locale.ROOT).trim();
        all.removeIf(e -> {
            if (chip == 1 && !Library.favorite(e.path())) return true;
            if (chip >= 2 && e.format() != Formats.Format.values()[chip - 2]) return true;
            return !q.isEmpty() && !(e.folder() + "/" + e.name()).toLowerCase(Locale.ROOT).contains(q);
        });
        switch (NmConfig.get().sortMode) {
            case 1 -> all.sort(Comparator.comparing(e -> e.name().toLowerCase(Locale.ROOT)));
            case 2 -> all.sort(Comparator.comparingLong(Library.Entry::size).reversed());
            default -> {}
        }
        // favourites float to the top (stable sort keeps the chosen order inside each group)
        all.sort(Comparator.comparing(e -> !Library.favorite(e.path())));
        entries = all;
        if (selected != null && entries.stream().noneMatch(e -> e.path().equals(selected.path()))) selected = null;
    }

    private void renderLibrary(Gfx g, int s) {
        NmConfig c = NmConfig.get();
        int x = cx, y = cy;
        if (page == Page.LITEMATICA) { renderLitematicaBanner(g, cx, cy, cw); y += 56; }
        // header: chips + source + sort + view
        String[] chips = {"All", "★ Favorites", "Nightmatic", "Schem", "Litematic"};
        for (int i = 0; i < chips.length; i++) {
            int w = Ui.w(chips[i]) + 16;
            final int ci = i;
            chip(g, "chip" + i, x, y, w, 20, chips[i], chip == i, () -> { chip = ci; scrollTarget = 0; refilter(); });
            x += w + 4;
        }
        int rx = cx + cw - 44;
        ibtn(g, "folder", rx + 24, y, 20, 20, "⌸", Widgets.Style.ICON, true, () -> Actions.openFolder(curSource().dir()));
        ibtn(g, "view", rx, y, 20, 20, c.gridView ? "☰" : "▦", Widgets.Style.ICON, true, () -> { c.gridView = !c.gridView; NmConfig.save(); listAt = System.currentTimeMillis(); });
        String sortName = new String[]{"Newest", "Name", "Size"}[Math.floorMod(c.sortMode, 3)];
        int sw = Ui.w("Sort: " + sortName) + 16;
        rx -= sw + 4;
        ibtn(g, "sort", rx, y, sw, 20, "Sort: " + sortName, Widgets.Style.GHOST, true, () -> { c.sortMode = (c.sortMode + 1) % 3; NmConfig.save(); refilter(); });
        int srcW = Ui.w("⌸ " + source.label) + 18;
        rx -= srcW + 4;
        if (rx > x + 4 && page == Page.LIBRARY) {
            ibtn(g, "src", rx, y, srcW, 20, "⌸ " + source.label, Widgets.Style.GHOST, true, () -> {
                Library.Source[] all = Library.Source.values();
                source = all[(source.ordinal() + 1) % all.length];
                selected = null;
                scrollTarget = 0;
                Library.invalidate();
                refilter();
            });
        }

        // drawer animation
        drawer = Ui.approach(drawer, selected != null ? 1 : 0, 14f, dt);
        int drawerW = (int) (196 * Ui.easeOutCubic(drawer));
        int gridW = cw - (drawerW > 0 ? drawerW + 8 : 0);
        int top = viewTop();
        pushClip(g, cx - 6, top, cx + gridW + 6, cy + ch);
        int gy = top + 4 - s;
        if (entries.isEmpty()) {
            Library.Source src0 = curSource();
            String msg = chip == 1 ? "No favourites yet - right-click a schematic → Favourite" : src0 == Library.Source.NIGHTMATICA
                    ? "Nothing saved yet. Select an area and press Save." : "No schematics in " + src0.dir().getFileName() + "/";
            Ui.textCentered(g, font, msg, cx + gridW / 2, top + viewH() / 2 - 4, Theme.MUTED);
            if (src0 != Library.Source.NIGHTMATICA)
                ibtn(g, "openSrc", cx + gridW / 2 - 50, top + viewH() / 2 + 10, 100, 20, "Open folder", Widgets.Style.GHOST, true, () -> Actions.openFolder(src0.dir()));
            contentH = 0;
        } else if (c.gridView) {
            int gap = 8;
            int cols = Math.max(2, (gridW + gap) / (120 + gap));
            int cardW = (gridW - gap * (cols - 1)) / cols;
            int cardH = 100;
            int rows = (entries.size() + cols - 1) / cols;
            contentH = rows * (cardH + gap) + 8;
            for (int i = 0; i < entries.size(); i++) {
                int col = i % cols, row = i / cols;
                int ex = cx + col * (cardW + gap), ey = gy + row * (cardH + gap);
                if (ey + cardH < top - 10 || ey > cy + ch + 10) continue;
                card(g, entries.get(i), i, ex, ey, cardW, cardH);
            }
        } else {
            int rowH = 26;
            contentH = entries.size() * (rowH + 4) + 8;
            for (int i = 0; i < entries.size(); i++) {
                int ey = gy + i * (rowH + 4);
                if (ey + rowH < top - 10 || ey > cy + ch + 10) continue;
                row(g, entries.get(i), i, cx, ey, gridW, rowH);
            }
        }
        popClip(g);
        if (drawerW > 4) renderDrawer(g, cx + cw - drawerW, top + 2, drawerW, viewH() - 4);
    }

    private void renderLitematicaBanner(Gfx g, int x, int y, int w) {
        int h = 48;
        int lc = Formats.Format.LITEMATIC.color;
        float a = Ui.easeOutCubic(Anim.progress(pageAt, 420));
        float old = Ui.alpha;
        Ui.alpha *= a;
        Ui.shadow(g, x, y + 2, w, h, 6, Theme.alpha(lc, 0.18f));
        Ui.card(g, x, y, w, h, 16, Theme.alpha(lc, 0.28f), Theme.alpha(lc, 0.5f));
        float pulse = 0.6f + 0.4f * (float) Math.sin(System.currentTimeMillis() / 600.0);
        Ui.glow(g, x + 24, y + h / 2, 44, Theme.alpha(lc, 0.35f * pulse));
        Ui.icon(g, '◈', x + 24, y + h / 2f, 22, 0xFFFFFFFF, 0);
        boolean inst = Nightmatica.litematicaInstalled();
        List<Library.Entry> all = Library.scanCached(Library.Source.LITEMATICA);
        int count = all.size();
        long kept = all.stream().filter(Library.Entry::kept).count();
        Ui.text(g, font, inst ? "Litematica detected" : "Litematica was removed - nothing was lost", x + 42, y + 10, 0xFFFFFFFF, true);
        String sub = count + " schematic" + (count == 1 ? "" : "s") + (NmConfig.get().keepLitematicaCopies
                ? " · copies kept in nightmatica/.litematica" + (kept > 0 ? " (" + kept + " only there)" : "") : " · keeping copies is off");
        int bw = 92, bx = x + w - 10 - bw * 3 - 8;
        Ui.text(g, font, Ui.clip(font, sub, Math.max(60, bx - x - 50)), x + 42, y + 24, 0xD0FFFFFF, false);
        Ui.alpha = old;
        Ui.alpha *= a;
        ibtn(g, "litSchem", bx, y + 14, bw, 20, "⇄ All → .schem", Widgets.Style.GHOST, count > 0, () -> { Actions.convertAll(Library.Source.LITEMATICA, Formats.Format.SCHEM); go(Page.JOBS); });
        ibtn(g, "litNm", bx + bw + 4, y + 14, bw, 20, "⇄ All → .nightm.", Widgets.Style.PRIMARY, count > 0, () -> { Actions.convertAll(Library.Source.LITEMATICA, Formats.Format.NIGHTMATIC); go(Page.JOBS); });
        ibtn(g, "litDir", bx + (bw + 4) * 2, y + 14, bw, 20, "Open folder", Widgets.Style.GHOST, true,
                () -> Actions.openFolder(java.nio.file.Files.isDirectory(Nightmatica.litematicaDir()) ? Nightmatica.litematicaDir() : Library.keptDir()));
        Ui.alpha = old;
    }

    private String cardId(Library.Entry e) { return "card:" + e.path(); }

    private void entryClick(Library.Entry e) {
        String id = cardId(e);
        long now = System.currentTimeMillis();
        if (id.equals(lastClickId) && now - lastClickAt < 350) {
            lastClickId = "";
            Actions.load(e.path(), NmConfig.get().loadAtOriginal);
            go(Page.PLACEMENT);
            return;
        }
        lastClickId = id;
        lastClickAt = now;
        Widgets.clickSound();
        selected = selected != null && selected.path().equals(e.path()) ? null : e;
    }

    private Identifier thumb(Library.Entry e, Library.Info info) {
        if (info == null || info.meta() == null || info.meta().preview == null) return null;
        return Thumbs.get(e.path() + "|" + e.modified(), info.meta().preview, info.meta().previewW, info.meta().previewH);
    }

    private void card(Gfx g, Library.Entry e, int index, int x, int y, int w, int h) {
        String id = cardId(e);
        // hover and clicks use the resting position; testing the lifted card made it flicker along its edge
        final int by = y;
        boolean hov = hot(x, by, w, h);
        float hv = anim(id, hov ? 1 : 0);
        float a = Ui.easeOutBack(Anim.progress(listAt + Math.min(index, 30) * 22L, 380));
        float fa = Ui.clamp01(Anim.progress(listAt + Math.min(index, 30) * 22L, 260));
        float old = Ui.alpha;
        Ui.alpha *= fa;
        y += Math.round((1 - a) * 14 - hv * 2);
        boolean sel = selected != null && selected.path().equals(e.path());
        float sv = anim(id + "#", sel ? 1 : 0);
        float on = Math.max(hv, sv);
        int fc = e.format().color;
        Ui.shadow(g, x, y + 3, w, h, 8, Theme.alpha(0xFF000000, 0.38f + 0.14f * hv));
        if (on > 0.02f) Ui.shadow(g, x, y, w, h, 7, Theme.alpha(Theme.ACCENT, 0.22f * on));
        Ui.card(g, x, y, w, h, 14, Theme.lerp(Theme.CARD, Theme.CARD_HI, on), Theme.alpha(Theme.ACCENT2, Math.max(hv * 0.4f, sv)));

        // preview
        int bx = x + 5, bw = w - 10, boxY = y + 5, bh = h - 36;
        Ui.pane(bx, boxY, bw, bh, 10).tint(Theme.WELL).shadow(0).bend(0.5f);
        pushClip(g, bx, boxY, bx + bw, boxY + bh);
        Ui.glow(g, bx + bw / 2, boxY + bh, (int) (bw * 1.1f), Theme.alpha(fc, 0.16f + 0.14f * hv));
        popClip(g);
        Library.Info info = Library.info(e);
        Identifier tex = thumb(e, info);
        if (tex != null) {
            int maxW = bw - 14, maxH = bh - 8;
            float k = Math.min(maxW / (float) info.meta().previewW, maxH / (float) info.meta().previewH);
            int tw = Math.max(1, Math.round(info.meta().previewW * k)), th = Math.max(1, Math.round(info.meta().previewH * k));
            g.blit(tex, bx + (bw - tw) / 2, boxY + (bh - th) / 2, 0, 0, tw, th, tw, th, tw, th, Ui.a(0xFFFFFFFF));
        } else {
            char glyph = switch (e.format()) { case NIGHTMATIC -> '☾'; case SCHEM -> '▣'; case LITEMATIC -> '◈'; };
            Ui.icon(g, glyph, bx + bw / 2f, boxY + bh / 2f, 26 + 3 * hv, Theme.lerp(fc, 0xFFFFFFFF, 0.25f * hv), 0);
        }
        shine(g, id, hov, hv, x, y, w, h, 14);

        // name and details
        Ui.text(g, font, Ui.clip(font, e.name(), w - 16), x + 8, y + h - 26, Theme.lerp(Theme.TEXT, 0xFFFFFFFF, hv), false);
        Ui.circle(g, x + 10, y + h - 11, 2, fc);
        String size = info != null && info.sx() > 0 ? Fmt.dims(info.sx(), info.sy(), info.sz()) : Fmt.bytes(e.size());
        Ui.text(g, font, Ui.clip(font, size, w - 26), x + 16, y + h - 14, Theme.MUTED, false);
        int line = Math.round((w - 20) * Ui.easeOutCubic(on));
        if (line > 3) Ui.roundGradient(g, x + (w - line) / 2, y + h - 3, line, 2, 1, Theme.ACCENT, Theme.ACCENT2);

        // format tag
        String tag = e.format().ext.substring(1).toUpperCase(Locale.ROOT);
        tagPill(g, bx + bw - 4, boxY + 4, tag, fc);
        if (e.kept()) tagPill(g, bx + bw - 4, boxY + 18, "KEPT", Theme.WARN);
        Ui.alpha = old;

        hit(x, by, w, h, () -> entryClick(e), () -> openCardMenu(e));
        // favourite star
        boolean fav = Library.favorite(e.path());
        if (fav || hv > 0.05f) {
            boolean sh = hot(x + 5, by + 5, 16, 16);
            Ui.alpha *= fa * (fav ? 1f : hv);
            Ui.text(g, font, fav ? "★" : "☆", bx + 5, boxY + 5, fav ? Theme.WARN : (sh ? Theme.TEXT : Theme.MUTED), true);
            Ui.alpha = old;
            hit(x + 5, by + 5, 16, 16, () -> { Widgets.clickSound(); Library.toggleFavorite(e.path()); filter(); });
        }
        // quick convert pills on hover
        if (hv > 0.05f) {
            List<Formats.Format> others = new ArrayList<>();
            for (Formats.Format f : Formats.Format.values()) if (f != e.format()) others.add(f);
            int pwid = (bw - 12) / 2;
            for (int k = 0; k < others.size(); k++) {
                Formats.Format to = others.get(k);
                int qx = bx + 4 + k * (pwid + 4);
                int restY = by + 5 + bh - 18;
                boolean phov = hot(qx, restY, pwid, 14);
                float pa = anim(id + ">" + to.id, phov ? 1 : 0);
                int qy = restY + (y - by) + Math.round((1 - hv) * 4);
                Ui.alpha *= fa * hv;
                Ui.round(g, qx, qy, pwid, 14, 7, Theme.lerp(0xC0101528, to.color, pa));
                Ui.roundOutline(g, qx, qy, pwid, 14, 7, Theme.alpha(to.color, 0.7f));
                String lbl = Ui.clip(font, "⇄ " + to.ext, pwid - 6);
                Ui.text(g, font, lbl, qx + (pwid - Ui.w(lbl)) / 2, qy + 3, Theme.lerp(to.color, 0xFF10131B, pa), false);
                Ui.alpha = old;
                hit(qx, restY, pwid, 14, () -> { Widgets.clickSound(); Actions.convert(e.path(), to); });
            }
        }
    }

    /** Small label that stays readable on top of any picture; {@code right} is its right edge. */
    private void tagPill(Gfx g, int right, int y, String s, int color) {
        int w = Ui.w(s) + 8;
        Ui.round(g, right - w, y, w, 12, 6, 0xA0101528);
        Ui.roundOutline(g, right - w, y, w, 12, 6, Theme.alpha(color, 0.45f));
        Ui.text(g, font, s, right - w + 4, y + 2, color, false);
    }

    private void row(Gfx g, Library.Entry e, int index, int x, int y, int w, int h) {
        String id = cardId(e);
        boolean hov = hot(x, y, w, h);
        float hv = anim(id, hov ? 1 : 0);
        float a = Ui.easeOutCubic(Anim.progress(listAt + Math.min(index, 30) * 15L, 260));
        float old = Ui.alpha;
        Ui.alpha *= a;
        x += (int) ((1 - a) * 16);
        boolean sel = selected != null && selected.path().equals(e.path());
        Ui.card(g, x, y, w, h, h / 2, Theme.lerp(Theme.CARD, Theme.CARD_HI, Math.max(hv, sel ? 0.8f : 0)), sel ? Theme.ACCENT2 : Theme.BORDER);
        Ui.circle(g, x + 11, y + h / 2, 3, e.format().color);
        boolean fav = Library.favorite(e.path());
        String name = (fav ? "★ " : "") + (e.kept() ? "[kept] " : "") + (e.folder().isEmpty() ? "" : e.folder() + "/") + e.name();
        Ui.text(g, font, Ui.clip(font, name, w - 200), x + 20, y + 5, fav ? Theme.WARN : Theme.TEXT, false);
        Ui.text(g, font, Ui.clip(font, e.format().ext + "  ·  " + Fmt.bytes(e.size()) + "  ·  " + Fmt.date(e.modified()), w - 200), x + 20, y + 15, Theme.DIM, false);
        Ui.alpha = old;
        hit(x, y, w, h, () -> entryClick(e), () -> openCardMenu(e));
        int bx = x + w - 6;
        for (Formats.Format to : Formats.Format.values()) {
            if (to == e.format()) continue;
            int bw = Ui.w("⇄ " + to.ext) + 12;
            bx -= bw + 4;
            Ui.alpha *= a;
            ibtn(g, id + ">" + to.id, bx, y + 5, bw, 16, "⇄ " + to.ext, Widgets.Style.GHOST, true, () -> Actions.convert(e.path(), to));
            Ui.alpha = old;
        }
    }

    private void renderDrawer(Gfx g, int x, int y, int w, int h) {
        Library.Entry e = selected;
        if (e == null) return;
        float a = Ui.easeOutCubic(drawer);
        float old = Ui.alpha;
        Ui.alpha *= a;
        Ui.shadow(g, x, y + 2, w, h, 6, 0x55000000);
        Ui.card(g, x, y, w, h, 16, 0x22FFFFFF, 0x28FFFFFF);
        int ix = x + 10, iw = w - 20;
        int ty = y + 10;
        Library.Info info = Library.info(e);
        int buttonsTop = y + h - 10 - 18 - 22 - 26 - 22 - 26;
        int prevH = Math.max(36, Math.min(110, buttonsTop - ty - 78));
        previewBox(g, e, info, ix, ty, iw, prevH);
        ty += prevH + 8;
        Ui.text(g, font, Ui.clip(font, e.name(), iw), ix, ty, Theme.TEXT, false);
        ty += 11;
        Ui.text(g, font, e.format().ext + " · " + Fmt.bytes(e.size()), ix, ty, e.format().color, false);
        ty += 12;
        if (info != null && info.meta() != null) {
            var m = info.meta();
            List<String> lines = new ArrayList<>();
            lines.add(Fmt.dims(info.sx(), info.sy(), info.sz()) + (m.nonAir >= 0 ? " · " + Fmt.compact(m.nonAir) + " blocks" : ""));
            if (m.author != null && !m.author.isEmpty()) lines.add("by " + m.author);
            if (m.hasOrigin) lines.add("@ " + m.originX + ", " + m.originY + ", " + m.originZ);
            if (m.missingSections > 0) lines.add("⚠ saved with unloaded chunks");
            if (e.kept()) lines.add("Kept copy - the original is gone");
            for (String l : lines) { Ui.text(g, font, Ui.clip(font, l, iw), ix, ty, Theme.MUTED, false); ty += 10; }
        }
        Ui.text(g, font, Fmt.date(e.modified()), ix, ty, Theme.DIM, false);
        Ui.alpha = old;

        // buttons from the bottom up
        int by = y + h - 10 - 18;
        int half = (iw - 4) / 2;
        Ui.alpha *= a;
        ibtn(g, "dDel", ix + half + 4, by, half, 18, "Delete", Widgets.Style.DANGER, true, () -> confirmDelete(e));
        ibtn(g, "dRen", ix, by, half, 18, "Rename", Widgets.Style.GHOST, true, () -> renameDialog(e));
        by -= 22;
        boolean fav = Library.favorite(e.path());
        ibtn(g, "dFav", ix, by, half, 18, fav ? "★ Unstar" : "☆ Star", Widgets.Style.GHOST, true, () -> { Library.toggleFavorite(e.path()); filter(); });
        ibtn(g, "dDir", ix + half + 4, by, half, 18, "Folder", Widgets.Style.GHOST, true, () -> Actions.openFolder(e.path().getParent()));
        by -= 26;
        List<Formats.Format> others = new ArrayList<>();
        for (Formats.Format f : Formats.Format.values()) if (f != e.format()) others.add(f);
        ibtn(g, "dCb", ix, by, iw, 18, "⇄ Convert to both", Widgets.Style.GHOST, true, () -> Actions.convert(e.path(), others));
        by -= 22;
        for (int k = 0; k < others.size(); k++) {
            Formats.Format to = others.get(k);
            ibtn(g, "dC" + k, ix + k * (half + 4), by, half, 18, "⇄ " + to.ext, Widgets.Style.GHOST, true, () -> Actions.convert(e.path(), to));
        }
        by -= 26;
        ibtn(g, "dLh", ix + half + 4, by, half, 20, "Load here", Widgets.Style.GHOST, true, () -> { Actions.load(e.path(), false); go(Page.PLACEMENT); });
        ibtn(g, "dLo", ix, by, half, 20, "Load", Widgets.Style.PRIMARY, true, () -> { Actions.load(e.path(), true); go(Page.PLACEMENT); });
        var backend = dev.nightmatica.net.NightNet.backend();
        if (backend != null && backend.canUpload()) {
            by -= 22;
            ibtn(g, "dUp", ix, by, half, 18, "⇪ Upload", Widgets.Style.GHOST, true, () -> { Actions.upload(e.path(), false); go(Page.JOBS); });
            ibtn(g, "dUpL", ix + half + 4, by, half, 18, "⇪ To FAWE clip", Widgets.Style.GHOST, true, () -> { Actions.upload(e.path(), true); go(Page.JOBS); });
        }
        Ui.alpha = old;
    }

    /** 3D model (or 2D map / status) of a schematic inside a rounded box; click-drag rotates, ⤢ enlarges. */
    private void previewBox(Gfx g, Library.Entry e, Library.Info info, int x, int y, int w, int h) {
        NmConfig c = NmConfig.get();
        Ui.pane(x, y, w, h, 12).tint(Theme.WELL).shadow(0).bend(0.6f);
        Ui.glow(g, x + w / 2, y + h - 6, w, Theme.alpha(Theme.ACCENT, 0.12f));
        Model3D.Status st = c.preview3d ? Model3D.request(e.path(), e.modified(), e.size(), forceModel) : Model3D.Status.NONE;
        forceModel = false;
        Model3D model = st == Model3D.Status.READY ? Model3D.cached(e.path(), e.modified()) : null;
        drawerView.spin = c.previewSpin;
        dvX = x; dvY = y; dvW = w; dvH = h;
        if (model != null) {
            Ui.glow(g, x + w / 2, y + h - 10, (int) (w * 0.7f), 0x40000000);
            pushClip(g, x, y, x + w, y + h);
            drawerView.draw(g, x, y, w, h, model, dt);
            popClip(g);
            if (!drawerView.hasFrame()) spinner(g, x + w / 2, y + h / 2, 8, Theme.ACCENT2);
            hit(x, y, w, h, () -> dragging = drawerView);
            boolean hov = hot(x, y, w, h);
            float hv = anim("pv" + e.path(), hov ? 1 : 0);
            if (hv > 0.02f) {
                float old = Ui.alpha;
                Ui.alpha *= hv;
                Ui.text(g, font, "drag to rotate", x + 6, y + h - 12, Theme.alpha(0xFFFFFFFF, 0.6f), false);
                Ui.alpha = old;
            }
            ibtn(g, "pvBig", x + w - 20, y + 3, 17, 17, "⤢", Widgets.Style.ICON, true, () -> openViewer(e));
        } else {
            Identifier tex = thumb(e, info);
            if (tex != null) {
                int pw0 = info.meta().previewW, ph0 = info.meta().previewH;
                int side = Math.min(w - 8, h - 8);
                int tw = pw0 >= ph0 ? side : Math.max(1, side * pw0 / ph0);
                int th = pw0 >= ph0 ? Math.max(1, side * ph0 / pw0) : side;
                g.blit(tex, x + (w - tw) / 2, y + (h - th) / 2, 0, 0, tw, th, tw, th, tw, th, Ui.a(0x99FFFFFF));
            }
            switch (st) {
                case BUILDING -> {
                    spinner(g, x + w / 2, y + h / 2 - 4, 8, Theme.ACCENT2);
                    Ui.textCentered(g, font, "Building 3D model…", x + w / 2, y + h / 2 + 10, Theme.MUTED);
                }
                case TOO_BIG -> ibtn(g, "pvBuild", x + w / 2 - 50, y + h / 2 - 9, 100, 18, "Build 3D preview", Widgets.Style.GHOST, true, () -> forceModel = true);
                case FAILED -> Ui.textCentered(g, font, "Could not read it", x + w / 2, y + h / 2 - 4, Theme.BAD);
                default -> { if (tex == null) Ui.textCentered(g, font, "3D preview off", x + w / 2, y + h / 2 - 4, Theme.DIM); }
            }
        }
    }

    private void openViewer(Library.Entry e) {
        viewer = e;
        viewerAt = System.currentTimeMillis();
        bigView.yaw = drawerView.yaw;
        bigView.pitch = drawerView.pitch;
        bigView.zoom = 1f;
        menu = null;
        Model3D.request(e.path(), e.modified(), e.size(), true);
    }

    private void renderViewer(Gfx g) {
        Library.Entry e = viewer;
        layer = 2;
        float a = Ui.easeOutCubic(Anim.progress(viewerAt, 260));
        float old = Ui.alpha;
        Ui.alpha *= a;
        Ui.sheet(g, px, py, pw, ph, 22);
        int w = pw - 40, h = ph - 40;
        int x = px + 20, y = py + 20;
        float sc = 0.92f + 0.08f * Ui.easeOutBack(Anim.progress(viewerAt, 340));
        g.push();
        g.translate(x + w / 2f, y + h / 2f);
        g.scale(sc, sc);
        g.translate(-(x + w / 2f), -(y + h / 2f));
        Ui.shadow(g, x, y + 4, w, h, 16, 0xAA000000);
        Ui.card(g, x, y, w, h, 20, 0x30000010, 0x30FFFFFF);
        Ui.glow(g, x + w / 2, y + h - 30, w, Theme.alpha(Theme.ACCENT, 0.16f));
        Ui.glow(g, x + w / 2, y + 40, w / 2, Theme.alpha(Theme.ACCENT2, 0.06f));
        Ui.textScaled(g, font, e.name(), x + 16, y + 13, 1.3f, Theme.TEXT, false);
        Model3D model = Model3D.cached(e.path(), e.modified());
        String info = e.format().ext + " · " + Fmt.bytes(e.size());
        if (model != null) info += " · model " + model.gx + "×" + model.gy + "×" + model.gz + (model.step > 1 ? " (1 cell = " + model.step + "³ blocks)" : "") + " · " + Fmt.compact(model.count) + " surface cells";
        Ui.text(g, font, Ui.clip(font, info, w - 60), x + 16, y + 29, Theme.MUTED, false);
        int vx = x + 10, vy = y + 44, vw = w - 20, vh = h - 80;
        if (model != null) {
            Ui.glow(g, vx + vw / 2, vy + vh - 18, (int) (vw * 0.6f), 0x50000000);
            pushClip(g, vx, vy, vx + vw, vy + vh);
            bigView.spin = NmConfig.get().previewSpin;
            bigView.draw(g, vx, vy, vw, vh, model, dt);
            popClip(g);
            if (!bigView.hasFrame()) spinner(g, vx + vw / 2, vy + vh / 2, 12, Theme.ACCENT2);
            hit(vx, vy, vw, vh, () -> dragging = bigView);
        } else {
            spinner(g, vx + vw / 2, vy + vh / 2, 12, Theme.ACCENT2);
            Ui.textCentered(g, font, "Building 3D model…", vx + vw / 2, vy + vh / 2 + 20, Theme.MUTED);
        }
        Ui.text(g, font, "Drag to turn · scroll to zoom · R resets", x + 16, y + h - 24, Theme.DIM, false);
        int bx = x + w - 16 - 70;
        ibtn(g, "vLoad", bx, y + h - 30, 70, 20, "Load", Widgets.Style.PRIMARY, true, () -> { viewer = null; Actions.load(e.path(), NmConfig.get().loadAtOriginal); go(Page.PLACEMENT); });
        bx -= 76;
        ibtn(g, "vSpin", bx, y + h - 30, 70, 20, NmConfig.get().previewSpin ? "Spin: on" : "Spin: off", Widgets.Style.GHOST, true, () -> {
            NmConfig c = NmConfig.get();
            c.previewSpin = !c.previewSpin;
            NmConfig.save();
        });
        bx -= 76;
        ibtn(g, "vReset", bx, y + h - 30, 70, 20, "⟲ Reset", Widgets.Style.GHOST, true, bigView::reset);
        ibtn(g, "vClose", x + w - 30, y + 10, 20, 20, "✕", Widgets.Style.ICON, true, () -> viewer = null);
        g.pop();
        Ui.alpha = old;
        layer = 0;
    }

    /**
     * One sweep of light when the mouse arrives. It always runs to the end, fades with the hover amount
     * {@code hv}, and can only start again after the card has fully calmed down.
     */
    private void shine(Gfx g, String id, boolean hov, float hv, int x, int y, int w, int h, int r) {
        if (hov) hoverStart.putIfAbsent(id, System.currentTimeMillis());
        Long st = hoverStart.get(id);
        if (st == null) return;
        float t = Anim.progress(st, 800);
        if (t < 1) Ui.shine(g, x, y, w, h, r, Ui.easeInOut(t), Theme.alpha(0xFFFFFFFF, 0.2f * hv));
        else if (!hov && hv < 0.03f) hoverStart.remove(id);
    }

    /** Rotating ring of dots. */
    private void spinner(Gfx g, int cx0, int cy0, int r, int color) {
        double t = System.currentTimeMillis() / 110.0;
        for (int i = 0; i < 8; i++) {
            double ang = (i / 8.0) * Math.PI * 2;
            float f = (float) (((i - t) % 8 + 8) % 8) / 8f;
            int dx = (int) Math.round(Math.cos(ang) * r), dy = (int) Math.round(Math.sin(ang) * r);
            Ui.circle(g, cx0 + dx, cy0 + dy, 2, Theme.alpha(color, 0.25f + 0.75f * (1 - f)));
        }
    }

    private void openCardMenu(Library.Entry e) {
        Widgets.clickSound();
        selected = e;
        CtxMenu m = new CtxMenu(mouseX, mouseY);
        m.item("Load", Theme.TEXT, () -> { Actions.load(e.path(), true); go(Page.PLACEMENT); });
        m.item("Load at my feet", Theme.TEXT, () -> { Actions.load(e.path(), false); go(Page.PLACEMENT); });
        m.item("View in 3D", Theme.ACCENT2, () -> openViewer(e));
        if (dev.nightmatica.net.NightNet.backend() != null && dev.nightmatica.net.NightNet.backend().canUpload()) {
            m.item("Upload to server (NightmaticaSRV)", Theme.ACCENT2, () -> { Actions.upload(e.path(), false); go(Page.JOBS); });
            m.item("Upload + load into FAWE clipboard", Theme.ACCENT2, () -> { Actions.upload(e.path(), true); go(Page.JOBS); });
        }
        m.sep();
        for (Formats.Format to : Formats.Format.values()) if (to != e.format()) m.item("Convert to " + to.ext, to.color, () -> Actions.convert(e.path(), to));
        m.sep();
        m.item(Library.favorite(e.path()) ? "Remove from favourites" : "Add to favourites", Theme.WARN, () -> { Library.toggleFavorite(e.path()); filter(); });
        m.item("Rename…", Theme.TEXT, () -> renameDialog(e));
        m.item("Show in folder", Theme.TEXT, () -> Actions.openFolder(e.path().getParent()));
        m.sep();
        m.item("Delete…", Theme.BAD, () -> confirmDelete(e));
        menu = m;
    }

    private void confirmDelete(Library.Entry e) {
        if (!NmConfig.get().confirmDelete) { doDelete(e); return; }
        Modal m = new Modal();
        m.title = "Delete schematic?";
        m.body = e.path().getFileName() + " will be deleted from disk" + (e.source() == Library.Source.LITEMATICA ? " (and its kept copy)" : "") + ". This cannot be undone.";
        m.button("Delete", Widgets.Style.DANGER, () -> doDelete(e));
        m.button("Cancel", Widgets.Style.GHOST, null);
        openModal(m);
    }

    private void doDelete(Library.Entry e) {
        if (e.source() == Library.Source.LITEMATICA) {
            Path tw = Library.twin(e.path());
            if (tw != null) Actions.delete(tw);
        }
        if (Actions.delete(e.path())) {
            Toasts.push("Deleted " + e.path().getFileName(), Theme.BAD);
            if (selected != null && selected.path().equals(e.path())) selected = null;
            Library.invalidate();
            filter();
        }
    }

    private void renameDialog(Library.Entry e) {
        Modal m = new Modal();
        m.title = "Rename";
        m.body = "New name for " + e.path().getFileName();
        String[] value = {e.name()};
        m.field = new Widgets.Field(0, 0, 220, 22, "Name", e.name(), "✎", s -> value[0] = s);
        m.button("Rename", Widgets.Style.PRIMARY, () -> {
            Path twin = e.source() == Library.Source.LITEMATICA ? Library.twin(e.path()) : null;
            Path np = Actions.rename(e.path(), value[0]);
            if (np != null && twin != null && java.nio.file.Files.isRegularFile(twin)) Actions.rename(twin, value[0]);
            if (np != null) {
                Toasts.push("Renamed to " + np.getFileName(), Theme.GOOD);
                selected = null;
                Library.invalidate();
                filter();
            }
        });
        m.button("Cancel", Widgets.Style.GHOST, null);
        openModal(m);
    }

    // ------------------------------------------------------------------ Placement page

    private int plInfoY;

    private void initPlacement() {
        Placement p = Actions.placement;
        NmConfig c = NmConfig.get();
        int y = cy + 6;
        plInfoY = y;
        y += 58;
        if (p == null) {
            btn(cx, y, 160, "Open Library", Widgets.Style.PRIMARY, () -> go(Page.LIBRARY));
            if (UndoStack.size() > 0) btn(cx + 166, y, 140, "↶ Undo last paste", Widgets.Style.GHOST, () -> { Actions.undo(); refresh(); });
            return;
        }
        label("POSITION", y, "corner with the smallest X / Y / Z");
        y += 14;
        int fw = 64;
        String[] ax = {"X", "Y", "Z"};
        for (int a = 0; a < 3; a++) {
            final int axis = a;
            int v = a == 0 ? p.origin.getX() : a == 1 ? p.origin.getY() : p.origin.getZ();
            Widgets.Field f = add(new Widgets.Field(cx + a * (fw + 4), y, fw, 20, ax[a], String.valueOf(v), s -> {
                try {
                    int n = Integer.parseInt(s);
                    BlockPos o = p.origin;
                    p.origin = new BlockPos(axis == 0 ? n : o.getX(), axis == 1 ? n : o.getY(), axis == 2 ? n : o.getZ());
                } catch (NumberFormatException ignored) {}
            }));
            f.digitsOnly();
        }
        int bx = cx + 3 * (fw + 4) + 2;
        btn(bx, y, 60, "To me", Widgets.Style.GHOST, () -> { p.origin = minecraft.player.blockPosition(); refresh(); });
        Widgets.Button orig = btn(bx + 64, y, 66, "Original", Widgets.Style.GHOST, () -> {
            p.origin = new BlockPos(p.clip.meta.originX, p.clip.meta.originY, p.clip.meta.originZ);
            refresh();
        });
        orig.active = p.clip.meta.hasOrigin;
        y += 24;
        int sw = (cw - 6 * 4) / 7;
        String[] lab = {"X-", "X+", "Y-", "Y+", "Z-", "Z+"};
        int[][] d = {{-1, 0, 0}, {1, 0, 0}, {0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}};
        for (int i = 0; i < 6; i++) {
            final int[] dd = d[i];
            btn(cx + i * (sw + 4), y, sw, lab[i], Widgets.Style.GHOST, () -> { p.origin = p.origin.offset(dd[0] * nudgeStep, dd[1] * nudgeStep, dd[2] * nudgeStep); refresh(); });
        }
        add(new Widgets.Cycle(cx + 6 * (sw + 4), y, sw, 20, "", new String[]{"1", "8", "16", "64"}, NightScreen::stepIndex,
                i -> nudgeStep = new int[]{1, 8, 16, 64}[i])).tip("Nudge step");
        y += 30;
        label("TRANSFORM", y);
        y += 14;
        int qw = (cw - 5 * 4) / 6;
        btn(cx, y, qw, "⟲ 90°", Widgets.Style.GHOST, () -> p.rotate(Rotation.COUNTERCLOCKWISE_90));
        btn(cx + (qw + 4), y, qw, "⟳ 90°", Widgets.Style.GHOST, () -> p.rotate(Rotation.CLOCKWISE_90));
        btn(cx + (qw + 4) * 2, y, qw, "180°", Widgets.Style.GHOST, () -> p.rotate(Rotation.CLOCKWISE_180));
        btn(cx + (qw + 4) * 3, y, qw, "Mirror X", Widgets.Style.GHOST, () -> p.toggleMirror(Mirror.FRONT_BACK));
        btn(cx + (qw + 4) * 4, y, qw, "Mirror Z", Widgets.Style.GHOST, () -> p.toggleMirror(Mirror.LEFT_RIGHT));
        btn(cx + (qw + 4) * 5, y, qw, "Reset", Widgets.Style.GHOST, () -> { p.rotation = Rotation.NONE; p.mirror = Mirror.NONE; });
        y += 30;
        int half = (cw - 6) / 2;
        label("GHOST BLOCKS", y, "see it in the world before you paste, or build it by hand");
        y += 14;
        toggle(cx, y, half, "Show ghost blocks", () -> c.ghost, v -> { c.ghost = v; Ghost.restart(); }, "Blocks that are still missing appear see-through around you; walk through the build before you paste it");
        toggle(cx + half + 6, y, half, "Mark wrong blocks red", () -> c.ghostWrong, v -> { c.ghostWrong = v; Ghost.restart(); }, null);
        y += 24;
        add(new Widgets.Cycle(cx, y, half, 20, "Layers", new String[]{"Everything", "One layer", "Up to layer"}, () -> c.layerMode, i -> { c.layerMode = i; NmConfig.save(); Ghost.restart(); refresh(); })).tip("Build floor by floor. Layer up and Layer down can be bound in Controls.");
        add(new Widgets.Slider(cx + half + 6, y, half, 20, "Distance", 4, 32, 1, () -> c.ghostRange, v -> { c.ghostRange = (int) v; Ghost.restart(); }, v -> (int) v + " blocks"));
        y += 24;
        if (c.layerMode != 0) {
            add(new Widgets.Slider(cx, y, cw, 20, "Layer", 1, Math.max(2, p.sizeY()), 1, () -> Math.min(p.sizeY(), Ghost.layer + 1), v -> { Ghost.layer = Math.min(p.sizeY(), (int) v) - 1; Ghost.restart(); }, v -> (int) v + " of " + p.sizeY()));
            y += 24;
        }
        y += 6;
        label("PASTE", y);
        y += 14;
        toggle(cx, y, cw, "Replace everything in the area", () -> c.fullReplace, v -> { c.fullReplace = v; refresh(); },
                "On: the area ends up exactly like the schematic. Its air clears the blocks that were there. Off: choose below what gets replaced.");
        y += 24;
        if (!c.fullReplace) {
            toggle(cx, y, half, "Paste air", () -> c.pasteAir, v -> c.pasteAir = v, "Off: blocks stay where the schematic has air.");
            add(new Widgets.Cycle(cx + half + 6, y, half, 20, "Replace", new String[]{"Everything", "Only air", "Only blocks"}, () -> c.replaceMode, i -> { c.replaceMode = i; NmConfig.save(); }));
            y += 24;
        }
        toggle(cx, y, half, "Skip blocks already correct", () -> c.skipIdentical, v -> c.skipIdentical = v,
                "Compares with the world first and only changes what differs - re-pasting a map is much faster.");
        toggle(cx + half + 6, y, half, "Block entities", () -> c.pasteBlockEntities, v -> c.pasteBlockEntities = v, "Chest contents, sign text...");
        y += 24;
        toggle(cx, y, c.fullReplace ? cw : half, "Entities", () -> c.pasteEntities, v -> c.pasteEntities = v, "Item frames, armor stands...");
        if (!c.fullReplace) add(new Widgets.Cycle(cx + half + 6, y, half, 20, "Fluids", new String[]{"All", "Sources only", "None"}, () -> c.fluidMode, i -> { c.fluidMode = i; NmConfig.save(); }));
        y += 24;
        add(new Widgets.Cycle(cx, y, half, 20, "Mode", new String[]{"Auto", "Direct (SP)", "Commands", "Cmd + WorldEdit"}, () -> c.pasteMode, i -> { c.pasteMode = i; NmConfig.save(); }))
                .tip("Auto: direct world writes in singleplayer; on servers /fill (and //set when WorldEdit/FAWE is there). Needs OP on servers.");
        add(new Widgets.Slider(cx + half + 6, y, half, 20, "Commands / tick", 1, 60, 1, () -> c.commandsPerTick, v -> c.commandsPerTick = (int) v,
                v -> (int) v + "  (" + (int) v * 20 + "/s)")).tip("Lower this if the server kicks you or lags. Ops are not spam-kicked by vanilla.");
        y += 30;
        Job pj = null;
        for (Job j : JobManager.active()) if (j instanceof PasteJob) pj = j;
        int third = (cw - 8) / 3;
        if (pj == null) {
            add(new Widgets.Button(cx, y, third, 24, "☾  Paste", Widgets.Style.PRIMARY, () -> { NmConfig.save(); if (Actions.paste(null) != null) go(Page.JOBS); else refresh(); }));
        } else {
            final Job pjf = pj;
            add(new Widgets.Button(cx, y, third, 24, "Cancel paste", Widgets.Style.DANGER, () -> { pjf.cancel(); refresh(); }));
        }
        Widgets.Button u = add(new Widgets.Button(cx + third + 4, y, third, 24, "↶ Undo (" + UndoStack.size() + ")", Widgets.Style.GHOST, () -> { Actions.undo(); refresh(); }));
        u.active = UndoStack.size() > 0;
        add(new Widgets.Button(cx + (third + 4) * 2, y, third, 24, "Unload", Widgets.Style.DANGER, () -> { Actions.unload(); refresh(); }));
        y += 30;
        btn(cx, y, half, "Verify against world", Widgets.Style.GHOST, () -> { Actions.verify(); go(Page.JOBS); })
                .tip("Outlines every block that differs from the schematic (loaded chunks)");
        btn(cx + half + 6, y, half, "Material list", Widgets.Style.GHOST, () -> { loadMaterials(); go(Page.TOOLS); });
        y += 24;
        contentH = Math.max(contentH, y + 22 - cy);
    }

    private void renderPlacement(Gfx g, int s) {
        Placement p = Actions.placement;
        int y = plInfoY - s;
        if (p == null) {
            statCard(g, cx, y, cw, 50, "PLACEMENT", "Nothing loaded", "Load a schematic from the Library to place and paste it.", Theme.ACCENT2);
            return;
        }
        statCard(g, cx, y, cw, 50, "PLACEMENT", p.name, Fmt.dims(p.sizeX(), p.sizeY(), p.sizeZ()) + " · " + Fmt.compact((long) p.sizeX() * p.sizeY() * p.sizeZ()) + " blocks · "
                + p.clip.blockEntities.size() + " block entities · " + p.clip.entities.size() + " entities", Theme.ACCENT2);
        PasteJob.Mode m = PasteJob.autoMode();
        String why = PasteJob.blocker(m);
        String modeLine = why != null ? "⚠ " + why : "Pastes with " + switch (m) {
            case DIRECT -> "direct world writes";
            case COMMANDS -> "/fill + /setblock (OP)";
            case WORLDEDIT -> (Cmd.fawe() ? "FAWE" : "WorldEdit") + " //set + /fill (OP)";
        };
        modeLine = Ui.clip(font, modeLine, cw / 2);
        int w = Ui.w(modeLine) + 14;
        Ui.round(g, cx + cw - w - 8, y + 8, w, 14, 7, 0x70080C1C);
        Ui.text(g, font, modeLine, cx + cw - w - 1, y + 11, why != null ? Theme.WARN : Theme.TEXT, false);
    }

    // ------------------------------------------------------------------ Jobs page

    private void renderJobs(Gfx g, int s) {
        List<Job> jobs = JobManager.all();
        int y = cy + 4 - s;
        if (jobs.isEmpty()) {
            Ui.textCentered(g, font, "Nothing has run yet. Saves, loads, conversions and pastes show up here.", cx + cw / 2, cy + ch / 2 - 4, Theme.MUTED);
            contentH = 0;
            return;
        }
        boolean anyDone = false;
        int i = 0;
        for (Job j : jobs) {
            if (j.finished()) anyDone = true;
            float a = Ui.easeOutCubic(Anim.progress(pageAt + i * 30L, 300));
            float old = Ui.alpha;
            Ui.alpha *= a;
            int h = 48;
            int accent = switch (j.state()) {
                case DONE -> Theme.GOOD;
                case FAILED -> Theme.BAD;
                case CANCELLED -> Theme.MUTED;
                case WAITING -> Theme.WARN;
                default -> Theme.ACCENT;
            };
            int yy = y + (int) ((1 - a) * 8);
            if (!j.finished()) Ui.shadow(g, cx, yy, cw, h, 5, Theme.alpha(accent, 0.18f + 0.08f * (float) Math.sin(System.currentTimeMillis() / 400.0)));
            Ui.card(g, cx, yy, cw, h, 16, Theme.CARD, Theme.alpha(accent, j.finished() ? 0.3f : 0.75f));
            Ui.circle(g, cx + 16, yy + 16, 8, Theme.alpha(accent, 0.18f));
            String icon = switch (j.state()) { case DONE -> "✔"; case FAILED -> "✖"; case CANCELLED -> "■"; case WAITING -> "…"; default -> "⚡"; };
            Ui.textCentered(g, font, icon, cx + 16, yy + 12, accent);
            int right = j.finished() ? 10 : (j instanceof CaptureJob && j.state() == Job.State.WAITING ? 150 : 80);
            Ui.text(g, font, Ui.clip(font, j.title, cw - right - 90), cx + 32, yy + 7, Theme.TEXT, false);
            String pct = j.finished() ? Fmt.duration(j.elapsedMs()) : Math.round(j.fraction() * 100) + "%";
            Ui.text(g, font, pct, cx + cw - right - Ui.w(pct), yy + 7, accent, false);
            String line = j.finished() ? j.result() : j.stage() + (j.detail().isEmpty() ? "" : " · " + j.detail());
            long eta = j.etaMs();
            if (!j.finished() && eta > 0) line += " · ~" + Fmt.duration(eta) + " left";
            Ui.text(g, font, Ui.clip(font, line, cw - right - 40), cx + 32, yy + 19, Theme.MUTED, false);
            float frac = (float) j.fraction();
            float shown = anim("jobbar" + System.identityHashCode(j), frac);
            int barW = cw - 42 - (j.finished() ? 0 : right - 10);
            Ui.bar(g, cx + 32, yy + 34, barW, 4, j.finished() ? 1f : shown, accent);
            if (!j.finished() && j.state() == Job.State.RUNNING) {
                int sx = cx + 32 + (int) (((System.currentTimeMillis() % 1600) / 1600f) * barW * shown);
                Ui.glow(g, sx, yy + 36, 14, Theme.alpha(0xFFFFFFFF, 0.35f));
            }
            Ui.alpha = old;
            if (!j.finished()) {
                ibtn(g, "jc" + System.identityHashCode(j), cx + cw - 70, yy + 14, 60, 20, "Cancel", Widgets.Style.DANGER, true, j::cancel);
                if (j instanceof CaptureJob cj && j.state() == Job.State.WAITING)
                    ibtn(g, "jf" + System.identityHashCode(j), cx + cw - 140, yy + 14, 66, 20, "Save now", Widgets.Style.PRIMARY, true, cj::finishNow);
            }
            y += h + 6;
            i++;
        }
        contentH = i * 54 + 34;
        if (anyDone) ibtn(g, "jclear", cx + cw - 110, y + 4, 110, 18, "Clear finished", Widgets.Style.GHOST, true, JobManager::clearFinished);
    }

    // ------------------------------------------------------------------ Tools page

    private void loadMaterials() {
        Placement p = Actions.placement;
        if (p == null) { Nightmatica.bad("Load a schematic first."); return; }
        materialsFor = p.name;
        materials = null;
        Actions.materials(l -> materials = l);
    }

    private final Map<net.minecraft.world.level.block.Block, Integer> have = new HashMap<>();
    private int haveAt = -100;

    private int haveOf(net.minecraft.world.level.block.Block b) {
        if (ticks - haveAt > 20) { have.clear(); haveAt = ticks; }
        return have.computeIfAbsent(b, Actions::carried);
    }

    /** Search box over every block of the game; the choice replaces {@code from} in the loaded schematic. */
    private void pickSwap(net.minecraft.world.level.block.Block from) {
        openPicker("Swap " + from.getName().getString() + " for...", "Type a block name", q -> {
            List<Pick> l = new ArrayList<>();
            for (net.minecraft.world.level.block.Block b : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
                String n = b.getName().getString(), id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(b).toString();
                if (b != from && matches(q, n + " " + id)) l.add(new Pick('▣', n, id.replace("minecraft:", ""), () -> { if (Actions.swap(from, b)) loadMaterials(); }));
            }
            l.sort(Comparator.comparingInt((Pick p) -> p.label.toLowerCase(Locale.ROOT).startsWith(q) ? 0 : 1).thenComparingInt(p -> p.label.length()));
            return l;
        });
    }

    private static boolean matches(String q, String text) {
        String t = text.toLowerCase(Locale.ROOT);
        for (String w : q.split("\\s+")) if (!t.contains(w)) return false;
        return true;
    }

    private void renderTools(Gfx g, int s) {
        int y = cy + 4 - s;
        int half = (cw - 8) / 2;
        // Clear area
        toolCard(g, cx, y, half, 74, "⌫", "Clear area", "Fill the selection with air (undoable). Uses the same fast paste engine.", Theme.BAD);
        ibtn(g, "tClear", cx + 10, y + 48, half - 20, 18, "Clear selection…", Widgets.Style.DANGER, Selection.complete(), () -> {
            Modal m = new Modal();
            m.title = "Clear " + Fmt.num(Selection.volume()) + " blocks?";
            m.body = "Everything inside the selection becomes air. You can undo it from Placement or with /nm undo.";
            m.button("Clear", Widgets.Style.DANGER, () -> { if (Actions.clearArea() != null) go(Page.JOBS); });
            m.button("Cancel", Widgets.Style.GHOST, null);
            openModal(m);
        });
        // Verify
        int vx = cx + half + 8;
        VerifyJob.Result vr = VerifyJob.last;
        String vdesc = vr == null ? "Compare the placed schematic with the world and outline every difference."
                : vr.total() == 0 ? "Last check: perfect match (" + Fmt.compact(vr.checked()) + " blocks)."
                : "Last: " + Fmt.compact(vr.missing()) + " missing · " + Fmt.compact(vr.wrong()) + " wrong · " + Fmt.compact(vr.extra()) + " extra";
        toolCard(g, vx, y, half, 74, "✔", "Verify placement", vdesc, Theme.GOOD);
        int vb = vr != null ? (half - 24) / 2 : half - 20;
        ibtn(g, "tVerify", vx + 10, y + 48, vb, 18, "Verify", Widgets.Style.PRIMARY, Actions.placement != null, () -> { Actions.verify(); go(Page.JOBS); });
        if (vr != null) ibtn(g, "tVclr", vx + 14 + vb, y + 48, vb, 18, "Hide outlines", Widgets.Style.GHOST, true, () -> VerifyJob.last = null);
        y += 82;
        // Batch convert
        toolCard(g, cx, y, cw, 74, "⇄", "Batch convert", "Convert every schematic of a folder. Originals are kept; results go to .minecraft/nightmatica/.", Theme.ACCENT2);
        int bx = cx + 10;
        for (Library.Source src : Library.Source.values()) {
            int w = Ui.w(src.label) + 16;
            chip(g, "bs" + src.ordinal(), bx, y + 48, w, 18, src.label, batchSource == src, () -> batchSource = src);
            bx += w + 4;
        }
        Ui.text(g, font, "→", bx + 2, y + 53, Theme.DIM, false);
        bx += 14;
        Formats.Format[] fs = Formats.Format.values();
        for (int i = 0; i < fs.length; i++) {
            int w = Ui.w(fs[i].ext) + 16;
            final int fi = i;
            chip(g, "bf" + i, bx, y + 48, w, 18, fs[i].ext, batchFormat == i, () -> batchFormat = fi);
            bx += w + 4;
        }
        int gw = Math.max(60, Math.min(110, cx + cw - 10 - bx - 4));
        ibtn(g, "tBatch", cx + cw - 10 - gw, y + 48, gw, 18, "Convert all", Widgets.Style.PRIMARY, true,
                () -> { Actions.convertAll(batchSource, fs[batchFormat]); go(Page.JOBS); });
        y += 82;
        // Materials
        Placement p = Actions.placement;
        boolean matsHere = materials != null && p != null && materialsFor.equals(p.name);
        int listH = matsHere ? Math.min(materials.size(), 40) * 14 + 6 : 0;
        toolCard(g, cx, y, cw, 74 + listH, "▤", "Materials & block swap",
                p == null ? "Load a schematic to count its blocks." : matsHere
                        ? materials.size() + " block types in " + materialsFor + ". Click one to swap it for another block." : "Count every block in " + p.name + ".", Theme.WARN);
        ibtn(g, "tMat", cx + 10, y + 48, 120, 18, "Count blocks", Widgets.Style.PRIMARY, p != null, this::loadMaterials);
        if (matsHere && !materials.isEmpty()) {
            if (Actions.edited) ibtn(g, "tSave", cx + 262, y + 48, 120, 18, "⬇ Save a copy", Widgets.Style.PRIMARY, true, Actions::saveCopy);
            ibtn(g, "tMatCopy", cx + 136, y + 48, 120, 18, "⧉ Copy as text", Widgets.Style.GHOST, true, () -> {
                StringBuilder sb = new StringBuilder("Materials for " + materialsFor + "\n");
                for (Actions.Material m : materials) sb.append(m.count()).append(" x ").append(m.block().getName().getString())
                        .append("  (").append(Fmt.compact((m.count() + 63) / 64)).append(" stacks)\n");
                minecraft.keyboardHandler.setClipboard(sb.toString());
                Toasts.push("Material list copied to the clipboard", Theme.GOOD);
            });
            long max = materials.get(0).count();
            int ly = y + 74;
            for (int i = 0; i < Math.min(40, materials.size()); i++) {
                Actions.Material m = materials.get(i);
                boolean mh = hot(cx + 6, ly - 1, cw - 12, 14);
                float mv = anim("mat" + i, mh ? 1 : 0);
                if (mv > 0.02f) Ui.round(g, cx + 6, ly - 1, cw - 12, 14, 7, Theme.alpha(0x30FFFFFF, mv));
                int have = haveOf(m.block()), barW = (int) ((cw - 330) * (m.count() / (double) Math.max(1, max)));
                Ui.text(g, font, Ui.clip(font, m.block().getName().getString(), 150), cx + 14, ly + 2, Theme.TEXT, false);
                Ui.round(g, cx + 172, ly + 3, Math.max(6, barW), 6, 3, Theme.alpha(Theme.ACCENT2, 0.75f));
                String n = Fmt.num(m.count()) + (have > 0 ? " · have " + Fmt.num(have) : "");
                if (mh) n = "⇄ Swap · " + n;
                Ui.text(g, font, n, cx + cw - 14 - Ui.w(n), ly + 2, have >= m.count() ? Theme.GOOD : Theme.MUTED, false);
                hit(cx + 6, ly - 1, cw - 12, 14, () -> { Widgets.clickSound(); pickSwap(m.block()); });
                ly += 14;
            }
        } else if (materials == null && p != null && materialsFor.equals(p.name)) {
            Ui.text(g, font, "Counting…", cx + 140, y + 53, Theme.MUTED, false);
        }
        y += 82 + listH;
        // Folders
        toolCard(g, cx, y, cw, 74, "⌸", "Folders", "Where schematics live. Nightmatica also lists Litematica's and WorldEdit's folders.", Theme.ACCENT);
        Library.Source[] srcs = Library.Source.values();
        int fw = (cw - 20 - (srcs.length - 1) * 4) / srcs.length;
        for (int i = 0; i < srcs.length; i++) {
            Library.Source src = srcs[i];
            ibtn(g, "tDir" + i, cx + 10 + i * (fw + 4), y + 48, fw, 18, "Open " + src.label, Widgets.Style.GHOST, true, () -> Actions.openFolder(src.dir()));
        }
        y += 82;
        contentH = y + s - cy;
    }

    private void toolCard(Gfx g, int x, int y, int w, int h, String icon, String title, String desc, int color) {
        boolean hov = hot(x, y, w, h);
        float hv = anim("tc" + title, hov ? 1 : 0);
        Ui.shadow(g, x, y + 2, w, h, 5, Theme.alpha(0xFF000000, 0.3f));
        Ui.card(g, x, y, w, h, 16, Theme.lerp(Theme.CARD, Theme.CARD_HI, hv * 0.4f), Theme.alpha(color, hv * 0.5f));
        Ui.pane(x + 9, y + 9, 24, 24, 12).tint(Theme.alpha(color, 0.55f)).shadow(0.3f);
        Ui.icon(g, icon.charAt(0), x + 21, y + 21, 13 + hv, 0xFFFFFFFF, 0);
        Ui.text(g, font, title, x + 40, y + 11, Theme.TEXT, false);
        int ly = y + 23;
        for (String l : Ui.wrap(desc, w - 52, 2)) { Ui.text(g, font, l, x + 40, ly, Theme.MUTED, false); ly += 10; }
    }

    // ------------------------------------------------------------------ Home page

    private void renderHome(Gfx g, int s) {
        int y = cy + 4 - s;
        // hero
        int hh = 74;
        float a = Ui.easeOutCubic(Anim.progress(pageAt, 420));
        Ui.pane(cx, y, cw, hh, 20).tint(Theme.alpha(Theme.lerp(Theme.ACCENT, Theme.ACCENT2, 0.3f), 0.42f)).shadow(0.6f);
        long t = System.currentTimeMillis();
        for (int i = 0; i < 14; i++) {
            float sx = (float) ((i * 0.6180339 + 0.13) % 1.0), sy = (float) ((i * 0.3819660 + 0.27) % 1.0);
            float tw = 0.4f + 0.6f * (0.5f + 0.5f * (float) Math.sin(t / 700.0 + i * 1.7));
            int px0 = cx + (int) (cw * 0.45f + sx * cw * 0.5f), py0 = y + 8 + (int) (sy * (hh - 16));
            Ui.glow(g, px0, py0, 6, Theme.alpha(0xFFFFFFFF, 0.6f * tw));
        }
        Ui.glow(g, cx + cw - 46, y + hh / 2, 96, 0x38FFFFFF);
        Ui.icon(g, '☾', cx + cw - 46, y + hh / 2f, 42, 0xFFFFFFFF, Anim.enabled() ? (float) Math.sin(t / 2600.0) * 0.12f : 0);
        if (minecraft.player != null) g.face(minecraft.player, cx + 16, y + 15, 20);
        String name = minecraft.player != null ? minecraft.player.getName().getString() : "builder";
        int hour = java.time.LocalTime.now().getHour();
        String greet = hour < 5 ? "Good night" : hour < 12 ? "Good morning" : hour < 18 ? "Good afternoon" : "Good evening";
        g.push();
        g.translate((1 - a) * -10, 0);
        Ui.textScaled(g, font, greet + ", " + name, cx + 44, y + 15, 1.6f, 0xFFFFFFFF, true);
        Ui.text(g, font, "Nightmatica " + (Nightmatica.VERSION.startsWith("V") ? "" : "V") + Nightmatica.VERSION + " · Minecraft " + MC.version(), cx + 44, y + 29, 0xD8FFFFFF, false);
        String tip = TIPS[(int) ((t / 9000) % TIPS.length)];
        Ui.text(g, font, Ui.clip(font, "Tip: " + tip, cw - 110), cx + 16, y + 54, 0xA8FFFFFF, false);
        g.pop();
        y += hh + 12;
        // tiles
        Page[] tiles = {Page.SAVE, Page.LIBRARY, Page.PLACEMENT, Page.TOOLS};
        String[] tileLabels = {"Save area", "Library", "Placement", "Tools"};
        int gap = 8;
        int tw0 = (cw - gap * 3) / 4;
        int th0 = 84;
        for (int i = 0; i < 4; i++) {
            int x = cx + i * (tw0 + gap);
            final Page pg = tiles[i];
            tile(g, "tile" + i, x, y, tw0, th0, pg.icon, tileLabels[i], i, () -> go(pg));
        }
        y += th0 + 12;
        // status
        int sw = (cw - 16) / 3;
        statCard(g, cx, y, sw, 46, "SELECTION", Selection.complete() ? Fmt.dims(Selection.sizeX(), Selection.sizeY(), Selection.sizeZ()) : "None",
                Selection.complete() ? Fmt.compact(Selection.volume()) + " blocks" : "Use the wand or /nm pos1", Theme.ACCENT);
        Placement p = Actions.placement;
        statCard(g, cx + sw + 8, y, sw, 46, "LOADED", p == null ? "Nothing" : p.name, p == null ? "Pick one in the Library" : Fmt.dims(p.sizeX(), p.sizeY(), p.sizeZ()), Theme.ACCENT2);
        int active = JobManager.active().size();
        statCard(g, cx + (sw + 8) * 2, y, sw, 46, "JOBS", active == 0 ? "Idle" : active + " running", active == 0 ? "Undo history: " + UndoStack.size() : "See the Jobs page", active == 0 ? Theme.GOOD : Theme.WARN);
        hit(cx, y, sw, 46, () -> { Widgets.clickSound(); go(Page.SELECTION); });
        hit(cx + sw + 8, y, sw, 46, () -> { Widgets.clickSound(); go(Page.PLACEMENT); });
        hit(cx + (sw + 8) * 2, y, sw, 46, () -> { Widgets.clickSound(); go(Page.JOBS); });
        y += 58;
        // recent
        List<Library.Entry> recent = Library.scanCached(Library.Source.NIGHTMATICA);
        Ui.text(g, font, "RECENT", cx, y, Theme.DIM, false);
        y += 13;
        if (recent.isEmpty()) {
            Ui.text(g, font, "Your saved schematics will show up here.", cx, y + 2, Theme.MUTED, false);
            y += 16;
        }
        for (int i = 0; i < Math.min(4, recent.size()); i++) {
            Library.Entry e = recent.get(i);
            String id = "rec" + i;
            boolean hov = hot(cx, y, cw, 24);
            float hv = anim(id, hov ? 1 : 0);
            Ui.card(g, cx, y, cw, 24, 12, Theme.lerp(Theme.CARD, Theme.CARD_HI, hv), Theme.BORDER);
            Ui.circle(g, cx + 11, y + 12, 3, e.format().color);
            Ui.text(g, font, Ui.clip(font, e.name() + e.format().ext, cw - 220), cx + 20, y + 8, Theme.TEXT, false);
            String meta = Fmt.bytes(e.size()) + " · " + Fmt.date(e.modified());
            Ui.text(g, font, meta, cx + cw - 62 - Ui.w(meta), y + 8, Theme.DIM, false);
            hit(cx, y, cw - 60, 24, () -> { Widgets.clickSound(); go(Page.LIBRARY); selected = e; });
            ibtn(g, id + "l", cx + cw - 54, y + 3, 48, 18, "Load", Widgets.Style.PRIMARY, true, () -> { Actions.load(e.path(), NmConfig.get().loadAtOriginal); go(Page.PLACEMENT); });
            y += 28;
        }
        contentH = y + s - cy + 4;
    }

    private static final String[] TIPS = {
            "Right-click a schematic in the Library for every action.",
            "Hover a schematic card to convert it to .schem or .litematic in one click.",
            "Save .schem and use //schem load + //paste -o on a FAWE server.",
            "Huge areas? .nightmatic has no size limit and saves in milliseconds.",
            "Verify (Tools) outlines every block that differs after a paste.",
            "Ctrl+F jumps to the Library search.",
            "Ctrl+K finds any page, action or schematic from anywhere.",
            "Load a schematic, close the menu and walk around it: ghost blocks show what is missing.",
            "Bind Layer up and Layer down in Controls to build a schematic floor by floor.",
            "Tools can swap any block of a loaded schematic for another one.",
            "Container Memory remembers chests you open on servers.",
            "Turn on Auto-Tour (OP) to capture areas bigger than your render distance.",
    };

    private void tile(Gfx g, String id, int x, int y, int w, int h, char icon, String label, int index, Runnable r) {
        final int by = y;
        boolean hov = hot(x, by, w, h);
        float hv = anim(id, hov ? 1 : 0);
        float a = Ui.easeOutCubic(Anim.progress(pageAt + 80 + index * 50L, 340));
        float old = Ui.alpha;
        Ui.alpha *= a;
        y += Math.round((1 - a) * 12 - hv * 2);
        Ui.shadow(g, x, y + 3, w, h, 8, Theme.alpha(0xFF000000, 0.36f));
        if (hv > 0.02f) Ui.shadow(g, x, y, w, h, 7, Theme.alpha(Theme.ACCENT, 0.24f * hv));
        Ui.card(g, x, y, w, h, 18, Theme.lerp(Theme.CARD, Theme.CARD_HI, hv), Theme.alpha(Theme.ACCENT2, hv * 0.5f));
        // icon on a drop of coloured glass
        float bs = 36 + 3 * hv, by0 = y + 31;
        Ui.pane(x + (w - bs) / 2, by0 - bs / 2, bs, bs, bs / 2).tint(Theme.alpha(Theme.lerp(Theme.ACCENT, Theme.ACCENT2, 0.25f + 0.3f * hv), 0.72f)).glow(0.1f * hv).shadow(0.7f);
        Ui.icon(g, icon, x + w / 2f, by0, 18 + 2 * hv, 0xFFFFFFFF, 0);
        shine(g, id, hov, hv, x, y, w, h, 18);
        Ui.text(g, font, label, x + (w - Ui.w(label)) / 2, y + h - 20, Theme.lerp(Theme.TEXT, 0xFFFFFFFF, hv), false);
        int line = Math.round((w - 24) * Ui.easeOutCubic(hv));
        if (line > 3) Ui.roundGradient(g, x + (w - line) / 2, y + h - 3, line, 2, 1, Theme.ACCENT, Theme.ACCENT2);
        Ui.alpha = old;
        hit(x, by, w, h, () -> { Widgets.clickSound(); r.run(); });
    }

    private void statCard(Gfx g, int x, int y, int w, int h, String title, String big, String sub, int color) {
        boolean hov = hot(x, y, w, h);
        float hv = anim("st" + title + x, hov ? 1 : 0);
        Ui.card(g, x, y, w, h, 14, Theme.lerp(Theme.CARD, Theme.CARD_HI, hv * 0.6f), Theme.alpha(color, 0.25f + hv * 0.35f));
        Ui.text(g, font, title, x + 10, y + 7, Theme.DIM, false);
        Ui.text(g, font, Ui.clip(font, big, w - 20), x + 10, y + 18, Theme.TEXT, false);
        Ui.text(g, font, Ui.clip(font, sub, w - 20), x + 10, y + 30, Theme.MUTED, false);
    }

    // ------------------------------------------------------------------ Appearance / Audio / Settings

    private int swatchY, nowPlayingY;

    private int half0() { return (cw - 6) / 2; }

    private void initAppearance() {
        NmConfig c = NmConfig.get();
        int y = cy + 6;
        label("ACCENT", y);
        y += 14;
        swatchY = y;
        y += 46;
        label("LIQUID GLASS", y);
        y += 14;
        add(new Widgets.Slider(cx, y, half0(), 22, "Light bending", 0, 2, 0.1, () -> c.glassBend, v -> c.glassBend = (float) v, v -> Math.round(v * 100) + "%")).tip("How strongly the edges bend the world behind the menu");
        add(new Widgets.Slider(cx + half0() + 6, y, half0(), 22, "Darken the world", 0, 0.8, 0.05, () -> c.glassDim, v -> c.glassDim = (float) v, v -> Math.round(v * 100) + "%"));
        y += 26;
        add(new Widgets.Cycle(cx, y, half0(), 20, "Detail", new String[]{"Low", "Medium", "High"}, () -> c.glassDetail, i -> { c.glassDetail = i; NmConfig.save(); })).tip("Lower this if the menu stutters. The glass is drawn by the processor.");
        y += 30;
        label("MOTION", y);
        y += 14;
        int half = (cw - 6) / 2;
        toggle(cx, y, half, "Animations", () -> c.animations, v -> c.animations = v, "Page transitions, card entrances, hover lifts");
        add(new Widgets.Slider(cx + half + 6, y, half, 20, "Animation speed", 0.5, 2.0, 0.1, () -> c.animationSpeed, v -> c.animationSpeed = (float) v,
                v -> String.format(Locale.ROOT, "%.1fx", v)));
        y += 24;
        toggle(cx, y, half, "Ambient particles", () -> c.particles, v -> { c.particles = v; particles.resize(v ? c.particleCount : 0); }, null);
        add(new Widgets.Slider(cx + half + 6, y, half, 20, "Particle count", 10, 250, 10, () -> c.particleCount,
                v -> { c.particleCount = (int) v; if (c.particles) particles.resize(c.particleCount); }, v -> String.valueOf((int) v)));
        y += 24;
        toggle(cx, y, half, "Remember last page", () -> c.rememberPage, v -> c.rememberPage = v, null);
        toggle(cx + half + 6, y, half, "Click sounds", () -> c.uiSounds, v -> c.uiSounds = v, null);
        y += 30;
        label("EFFECTS", y);
        y += 14;
        toggle(cx, y, half, "Twinkling starfield", () -> c.starfield, v -> c.starfield = v, null);
        toggle(cx + half + 6, y, half, "Constellation lines", () -> c.constellations, v -> c.constellations = v, "Faint lines between particles that drift close together");
        y += 24;
        toggle(cx, y, half, "Cursor trail", () -> c.cursorTrail, v -> c.cursorTrail = v, null);
        toggle(cx + half + 6, y, half, "Click sparkles", () -> c.clickSparkles, v -> c.clickSparkles = v, "A little burst and ripple wherever you click");
        y += 30;
        label("3D PREVIEW", y);
        y += 14;
        toggle(cx, y, half, "3D model of the selected file", () -> c.preview3d, v -> c.preview3d = v, "Shown in the Library side panel; click ⤢ for a big viewer");
        toggle(cx + half + 6, y, half, "Spin automatically", () -> c.previewSpin, v -> c.previewSpin = v, null);
        y += 30;
        label("WORLD OVERLAY", y);
        y += 14;
        toggle(cx, y, half, "Show boxes", () -> c.renderSelection, v -> c.renderSelection = v, null);
        toggle(cx + half + 6, y, half, "Size labels on edges", () -> c.renderLabels, v -> c.renderLabels = v, null);
        y += 24;
        toggle(cx, y, half, "Tinted box faces", () -> c.renderFaces, v -> c.renderFaces = v, null);
        add(new Widgets.Slider(cx + half + 6, y, half, 20, "Label size", 0.5, 2.5, 0.1, () -> c.labelScale, v -> c.labelScale = (float) v, v -> String.format(Locale.ROOT, "%.1fx", v)));
        y += 24;
        toggle(cx, y, half, "HUD (wand, layer, job cards)", () -> c.showHud, v -> c.showHud = v, null);
    }

    private void renderAppearance(Gfx g, int s) {
        NmConfig c = NmConfig.get();
        int y = swatchY - s;
        int n = Theme.ACCENT_NAMES.length;
        int w = (cw - (n - 1) * 6) / n;
        for (int i = 0; i < n; i++) {
            int x = cx + i * (w + 6);
            boolean sel = c.accent == i;
            boolean hov = hot(x, y, w, 40);
            float hv = anim("sw" + i, hov ? 1 : 0);
            float sv = anim("sws" + i, sel ? 1 : 0);
            int col = Theme.accent(i);
            Ui.card(g, x, y, w, 40, 14, Theme.lerp(Theme.CARD, Theme.CARD_HI, hv), Theme.alpha(col, sv));
            if (sv > 0.02f) Ui.glow(g, x + w / 2, y + 14, 34, Theme.alpha(col, 0.45f * sv));
            Ui.pane(x + w / 2f - 8 - hv, y + 6 - hv, 16 + hv * 2, 16 + hv * 2, 9).tint(Theme.alpha(col, 0.88f)).shadow(0.5f);
            if (sv > 0.5f) Ui.ring(g, x + w / 2, y + 14, 11, Theme.alpha(0xFFFFFFFF, sv));
            Ui.textFit(g, Theme.ACCENT_NAMES[i], x + w / 2f, y + 31, w - 8, sel ? Theme.TEXT : Theme.MUTED);
            final int ai = i;
            hit(x, y, w, 40, () -> { Widgets.clickSound(); c.accent = ai; Theme.apply(); NmConfig.save(); });
        }
    }

    private void initAudio() {
        NmConfig c = NmConfig.get();
        int y = cy + 6;
        nowPlayingY = y;
        y += 64;
        label("MUSIC", y);
        y += 14;
        int half = (cw - 6) / 2;
        toggle(cx, y, half, "Ambient menu music", () -> c.music, v -> { c.music = v; MenuMusic.restart(); }, "Soft, original ambient tracks that fade in while the menu is open");
        add(new Widgets.Slider(cx + half + 6, y, half, 20, "Volume", 0, 1, 0.05, () -> c.musicVolume, v -> c.musicVolume = (float) v, v -> Math.round(v * 100) + "%"));
        y += 24;
        String[] tracks = new String[MenuMusic.TRACK_NAMES.length + 1];
        tracks[0] = "Alternate";
        System.arraycopy(MenuMusic.TRACK_NAMES, 0, tracks, 1, MenuMusic.TRACK_NAMES.length);
        add(new Widgets.Cycle(cx, y, half, 20, "Track", tracks, () -> c.musicTrack + 1, i -> { c.musicTrack = i - 1; NmConfig.save(); MenuMusic.restart(); }));
        toggle(cx + half + 6, y, half, "Click sounds", () -> c.uiSounds, v -> c.uiSounds = v, null);
    }

    private void renderAudio(Gfx g, int s) {
        int y = nowPlayingY - s;
        boolean on = MenuMusic.playing();
        Ui.shadow(g, cx, y + 3, cw, 54, 6, 0x44000000);
        Ui.pane(cx, y, cw, 54, 18).tint(Theme.alpha(Theme.ACCENT, 0.4f)).shadow(0.5f);
        // equalizer
        long t = System.currentTimeMillis();
        for (int i = 0; i < 5; i++) {
            float v = on ? 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(t / (260.0 + i * 70) + i * 1.3)) : 0.15f;
            float hh = anim("eq" + i, v);
            int bh = Math.max(2, (int) (28 * hh));
            Ui.round(g, cx + 16 + i * 7, y + 41 - bh, 4, bh, 2, 0xE6FFFFFF);
        }
        Ui.text(g, font, on ? "NOW PLAYING" : "MUSIC OFF", cx + 60, y + 12, 0xB0FFFFFF, false);
        Ui.textScaled(g, font, on ? MenuMusic.nowPlaying() : "Silence", cx + 60, y + 24, 1.5f, 0xFFFFFFFF, true);
        ibtn(g, "nextTrack", cx + cw - 38, y + 16, 22, 22, "⏭", Widgets.Style.GHOST, true, () -> { MenuMusic.skip(); refresh(); });
        ibtn(g, "playPause", cx + cw - 64, y + 16, 22, 22, NmConfig.get().music ? "❚" : "▶", Widgets.Style.GHOST, true, () -> {
            NmConfig c = NmConfig.get();
            c.music = !c.music;
            NmConfig.save();
            MenuMusic.restart();
            refresh();
        });
    }

    private void initSettings() {
        NmConfig c = NmConfig.get();
        int y = cy + 6;
        int half = (cw - 6) / 2;
        label("WAND & SELECTION", y);
        y += 14;
        add(new Widgets.Field(cx, y, half, 20, "Wand item id", c.wandItem, s -> { if (s.contains(":")) { c.wandItem = s; NmConfig.save(); } }));
        toggle(cx + half + 6, y, half, "Wand enabled", () -> c.wandEnabled, v -> c.wandEnabled = v, null);
        y += 24;
        add(new Widgets.Slider(cx, y, half, 20, "Wand range", 16, 1024, 16, () -> c.wandRange, v -> c.wandRange = (int) v, v -> (int) v + " blocks"));
        add(new Widgets.Field(cx + half + 6, y, half, 20, "Author (empty = your name)", c.author, s -> { c.author = s; NmConfig.save(); }));
        y += 30;
        label("PERFORMANCE", y, "lower values keep weak PCs smooth");
        y += 14;
        add(new Widgets.Slider(cx, y, half, 20, "Speed (ms per tick)", 2, 30, 1, () -> c.tickBudgetMs, v -> c.tickBudgetMs = (int) v, v -> (int) v + " ms"))
                .tip("How much of each game tick jobs may use. Lower = smoother game, higher = faster jobs.");
        add(new Widgets.Slider(cx + half + 6, y, half, 20, "Worker threads", 0, 16, 1, () -> c.workerThreads, v -> c.workerThreads = (int) v,
                v -> (int) v == 0 ? "auto (" + NmConfig.get().threads() + ")" : String.valueOf((int) v)));
        y += 24;
        toggle(cx, y, half, "Write formats in parallel", () -> c.parallelWrites, v -> c.parallelWrites = v, null);
        add(new Widgets.Cycle(cx + half + 6, y, half, 20, "Compression", new String[]{"Fast", "Balanced", "Small"}, () -> c.compression, i -> { c.compression = i; NmConfig.save(); }));
        y += 24;
        toggle(cx, y, half, "Notify when jobs finish", () -> c.notifyDone, v -> c.notifyDone = v, "Plays a soft chime when a save, load or paste completes");
        y += 30;
        label("PASTING", y);
        y += 14;
        add(new Widgets.Slider(cx, y, half, 20, "Commands / tick", 1, 60, 1, () -> c.commandsPerTick, v -> c.commandsPerTick = (int) v, v -> (int) v + "  (" + (int) v * 20 + "/s)"));
        toggle(cx + half + 6, y, half, "Hide paste chat spam", () -> c.chatFilter, v -> c.chatFilter = v, "Hides /fill and WorldEdit feedback while pasting");
        y += 24;
        toggle(cx, y, half, "Paste Auto-Tour (OP)", () -> c.pasteAutoTour, v -> c.pasteAutoTour = v, "Teleports you to the parts of a server paste whose chunks are not loaded");
        toggle(cx + half + 6, y, half, "Load at original position", () -> c.loadAtOriginal, v -> c.loadAtOriginal = v, "Double-click / Load places it where it was saved (else at your feet)");
        y += 30;
        label("LIBRARY & DATA", y);
        y += 14;
        toggle(cx, y, half, "Keep copies of Litematica files", () -> c.keepLitematicaCopies, v -> { c.keepLitematicaCopies = v; if (v) Library.syncLitematica(true); },
                "Copies Litematica's schematics into nightmatica/.litematica so they survive removing Litematica");
        btn(cx + half + 6, y, half, "Copy Litematica files now", Widgets.Style.GHOST, () -> { Library.syncLitematica(true); Toasts.push("Copying Litematica schematics in the background", Theme.ACCENT2); });
        y += 24;
        toggle(cx, y, half, "Confirm before deleting", () -> c.confirmDelete, v -> c.confirmDelete = v, null);
        btn(cx + half + 6, y, half, "Forget Container Memory (" + ContainerMemory.size() + ")", Widgets.Style.DANGER, () -> { ContainerMemory.clear(); refresh(); });
        y += 24;
        btn(cx, y, half, "Upgrade saved files", Widgets.Style.GHOST, () -> { dev.nightmatica.FileUpgrade.start(true); go(Page.JOBS); })
                .tip("Re-writes .schem/.nightmatic files from older Nightmatica versions (fixes entities in FAWE). Originals go to .backup-v3/");
        toggle(cx + half + 6, y, half, "Paste through NightmaticaSRV", () -> c.serverPaste, v -> c.serverPaste = v,
                "When the server runs the NightmaticaSRV plugin, Paste uploads the schematic and the server pastes it with FAWE - no command spam");
        y += 24;
        btn(cx, y, half, "Open schematics folder", Widgets.Style.GHOST, () -> Actions.openFolder(Nightmatica.schematicsDir()));
        btn(cx + half + 6, y, half, "Import all Litematica files", Widgets.Style.GHOST, () -> { Actions.convertAll(Library.Source.LITEMATICA, Formats.Format.NIGHTMATIC); go(Page.JOBS); });
    }

    // ------------------------------------------------------------------ immediate-mode helpers

    private float anim(String id, float target) {
        Float v = anims.get(id);
        float cur = v == null ? target : v;
        cur = Ui.approach(cur, target, 14f, dt);
        anims.put(id, cur);
        return cur;
    }

    private boolean inClip(int x, int y) { return x >= clipX0 && x < clipX1 && y >= clipY0 && y < clipY1; }

    private boolean blocked() {
        if (closingAt != 0) return true;
        if (modal != null) return layer < 2 || inViewerOnly;
        return (viewer != null && layer < 2) || (menu != null && layer < 1);
    }

    private boolean hot(int x, int y, int w, int h) {
        return !blocked() && mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h && inClip(mouseX, mouseY);
    }

    private void hit(int x, int y, int w, int h, Runnable left) { hit(x, y, w, h, left, null); }

    private void hit(int x, int y, int w, int h, Runnable left, Runnable right) {
        int x0 = Math.max(x, clipX0), y0 = Math.max(y, clipY0), x1 = Math.min(x + w, clipX1), y1 = Math.min(y + h, clipY1);
        if (x1 <= x0 || y1 <= y0) return;
        hits.add(new Hit(x0, y0, x1 - x0, y1 - y0, layer, left, right));
    }

    private final ArrayDeque<int[]> clipStack = new ArrayDeque<>();

    private void pushClip(Gfx g, int x0, int y0, int x1, int y1) {
        clipStack.push(new int[]{clipX0, clipY0, clipX1, clipY1});
        clipX0 = Math.max(clipX0, x0); clipY0 = Math.max(clipY0, y0); clipX1 = Math.min(clipX1, x1); clipY1 = Math.min(clipY1, y1);
        g.enableScissor(x0, y0, x1, y1);
        glassClip();
    }

    private void popClip(Gfx g) {
        int[] c = clipStack.pop();
        clipX0 = c[0]; clipY0 = c[1]; clipX1 = c[2]; clipY1 = c[3];
        g.disableScissor();
        glassClip();
    }

    private void glassClip() {
        if (!Gfx.silent) return;
        if (clipStack.isEmpty()) glass.noClip();
        else glass.clip(Gfx.screenX(clipX0), Gfx.screenY(clipY0), Gfx.screenX(clipX1), Gfx.screenY(clipY1));
    }

    /** Immediate button: draws, animates, registers its click. */
    private boolean ibtn(Gfx g, String id, int x, int y, int w, int h, String label, Widgets.Style st, boolean enabled, Runnable r) {
        boolean hov = enabled && hot(x, y, w, h);
        float hv = anim("b:" + id, hov ? 1 : 0);
        float old = Ui.alpha;
        if (!enabled) Ui.alpha *= 0.4f;
        long[] fx = clickFx.get(id);
        float press = 0;
        if (fx != null) {
            press = 1 - Ui.easeOutCubic(Anim.progress(fx[0], 380));
            if (press <= 0) clickFx.remove(id);
        }
        Ui.button(g, x, y, w, h, label, st, hv, press, 0);
        Ui.alpha = old;
        if (enabled) hit(x, y, w, h, () -> { clickFx.put(id, new long[]{System.currentTimeMillis(), mouseX, mouseY}); Widgets.clickSound(); r.run(); });
        return hov;
    }

    private void chip(Gfx g, String id, int x, int y, int w, int h, String label, boolean selected, Runnable r) {
        boolean hov = hot(x, y, w, h);
        float hv = anim("c:" + id, hov ? 1 : 0);
        float sv = anim("cs:" + id, selected ? 1 : 0);
        Ui.button(g, x, y, w, h, label, Widgets.Style.CHIP, hv, 0, sv);
        hit(x, y, w, h, () -> { Widgets.clickSound(); r.run(); });
    }

    private void openModal(Modal m) {
        menu = null;
        if (modal != null && modal.field != null) removeWidget(modal.field);
        modal = m;
        if (m.field != null) {
            addWidget(m.field);
            setFocused(m.field);
            m.field.setFocused(true);
            m.field.moveCursorToEnd(false);
        }
    }

    private void closeModal() {
        if (modal == null) return;
        if (modal.field != null) { modal.field.setFocused(false); removeWidget(modal.field); }
        modal = null;
        setFocused(null);
    }

    // ------------------------------------------------------------------ rendering

    @Override
    protected void drawBack(Gfx g, int mx, int my, float pt) {}

    private float openFade() {
        if (closingAt != 0) return 1 - Ui.easeOutCubic(Anim.progress(closingAt, 200));
        return Ui.easeOutCubic(Anim.progress(opened, 260));
    }

    /**
     * Every frame the page is laid out twice: first silently, which only collects the panes of glass and moves
     * the animations; then, on top of the finished glass, text and icons are drawn.
     */
    @Override
    protected void drawScreen(Gfx g, int mx, int my, float pt) {
        long now = System.nanoTime();
        dt = Math.min(0.1f, (now - lastFrame) / 1e9f);
        lastFrame = now;
        if (closingAt != 0 && Anim.progress(closingAt, 200) >= 1f) { finishClose(); return; }
        // the photo of the world needs a frame or two to arrive
        if (!glass.hasBackdrop() && System.currentTimeMillis() - created < 700) { opened = System.currentTimeMillis(); return; }
        mouseX = mx;
        mouseY = my;
        if (ticks % 20 == 0) litTab = Library.litematicaTab();
        lastHits.clear();
        lastHits.addAll(hits);
        NmConfig c = NmConfig.get();
        particles.tick(dt, width, height, mx, my, Anim.enabled() ? Anim.speed() : 0.25f);
        lightX = Float.isNaN(lightX) ? mx : Ui.approach(lightX, mx, 7, dt);
        lightY = Float.isNaN(lightX) ? my : Ui.approach(lightY, my, 7, dt);
        Ui.frame();
        float fade = openFade();
        float k = Math.min((float) minecraft.getWindow().getWidth() / width, new int[]{640, 960, 1280}[c.glassDetail] / (float) width);
        int gw = Math.max(1, Math.round(width * k)), gh = Math.max(1, Math.round(height * k));
        Ui.glass = glass;
        try {
            Gfx.silent = true;
            Gfx.reset();
            glass.begin(gw, gh, k);
            try { layout(g, mx, my, pt, fade); } finally { Gfx.silent = false; }
            long t0 = System.nanoTime();
            boolean fresh = glass.render((now - glassStart) / 1e9f * Anim.speed(), Math.round(lightX), Math.round(lightY), 1, c.glassDim, c.glassBend, Theme.ACCENT & 0xFFFFFF, !Anim.enabled());
            if (live == null || live.w != gw || live.h != gh) {
                if (live != null) live.close();
                live = new Tex.Live(MC.id("ui/glass"), gw, gh, true);
                swiz = new int[gw * gh];
                fresh = true;
            }
            if (fresh) {
                int[] src = glass.out, dst = swiz;
                java.util.stream.IntStream.range(0, gh).parallel().forEach(y -> { for (int i = y * gw, n = i + gw; i < n; i++) { int p = src[i]; dst[i] = p & 0xFF00FF00 | (p & 255) << 16 | p >> 16 & 255; } });
                live.upload(dst);
                glassMs += ((System.nanoTime() - t0) / 1e6 - glassMs) * 0.05;
            }
            Ui.glassTex = live;
            Gfx.reset();
            Ui.alpha = 1;
            g.blit(live.id, 0, 0, 0, 0, width, height, gw, gh, gw, gh, Theme.alpha(0xFFFFFFFF, fade));
            Ui.alpha = fade;
            if (c.starfield) particles.renderStars(g, width, height, 0.7f);
            if (c.particles) particles.render(g, width, height, 0.6f);
            Ui.alpha = 1;
            float real = dt;
            dt = 0; // the first pass moved everything already
            layout(g, mx, my, pt, fade);
            dt = real;
            Ui.alpha = fade;
            particles.renderFx(g, 1f);
        } finally {
            Ui.glass = null;
            Ui.alpha = 1f;
        }
    }

    private final long glassStart = System.nanoTime();

    private void layout(Gfx g, int mx, int my, float pt, float fade) {
        hits.clear();
        clipStack.clear();
        tip = null;
        layer = 0;
        clipX0 = 0; clipY0 = 0; clipX1 = width; clipY1 = height;
        float sc = closingAt != 0 ? 1 - 0.04f * (1 - fade) : 0.93f + 0.07f * Ui.easeOutBack(Anim.progress(opened, 420));
        g.push();
        g.translate(width / 2f, height / 2f);
        g.scale(sc, sc);
        g.translate(-width / 2f, -height / 2f);
        Ui.alpha = fade;

        Ui.pane(px, py, pw, ph, 22).tint(Theme.PANEL).veil(0);
        renderDock(g);
        renderTopBar(g);

        // content
        scrollTarget = Math.max(0, Math.min(scrollTarget, maxScroll()));
        scroll = Anim.enabled() ? Ui.approach(scroll, scrollTarget, 18f, dt) : scrollTarget;
        if (Math.abs(scroll - scrollTarget) < 0.3f) scroll = scrollTarget;
        applyScroll();
        int s = Math.round(scroll);
        float pa = Ui.easeOutCubic(Anim.progress(pageAt, 300));
        pushClip(g, cx - 8, cy, cx + cw + 8, cy + ch);
        float old = Ui.alpha;
        Ui.alpha *= pa;
        g.push();
        g.translate((1 - pa) * 14, 0);
        for (Label l : labels) {
            int ly = l.y - s;
            if (ly < viewTop() - 12 || ly > cy + ch) continue;
            Ui.text(g, font, l.text, cx, ly, Theme.DIM, false);
            if (l.sub != null) Ui.text(g, font, Ui.clip(font, l.sub, cw - Ui.w(l.text) - 12), cx + Ui.w(l.text) + 8, ly, Theme.alpha(Theme.DIM, 0.7f), false);
        }
        switch (page) {
            case HOME -> renderHome(g, s);
            case SELECTION -> renderSelection(g, s);
            case SAVE -> renderSave(g, s);
            case LIBRARY, LITEMATICA -> renderLibrary(g, s);
            case PLACEMENT -> renderPlacement(g, s);
            case JOBS -> renderJobs(g, s);
            case TOOLS -> renderTools(g, s);
            case APPEARANCE -> renderAppearance(g, s);
            case AUDIO -> renderAudio(g, s);
            default -> {}
        }
        g.pop();
        Ui.alpha = old;
        popClip(g);
        pushClip(g, cx - 8, viewTop(), cx + cw + 8, cy + ch);
        boolean reach = topLayer() == 0 && closingAt == 0 && my >= viewTop() && my < cy + ch;
        drawContent(g, reach ? mx : -999, reach ? my : -999, pt);
        popClip(g);
        renderScrollbar(g);

        // overlays
        g.layer();
        renderDockLabel(g);
        if (tip != null && topLayer() == 0) renderTip(g, tip, mx, my);
        Toasts.render(g, font, px + pw - 12, py + ph - 10, 260);
        if (menu != null) { g.layer(); renderMenu(g); }
        if (viewer != null) { g.layer(); inViewerOnly = true; renderViewer(g); inViewerOnly = false; }
        if (modal != null) { g.layer(); renderModal(g, mx, my, pt); }
        g.pop();
    }

    private void renderTip(Gfx g, String s, int mx, int my) {
        List<String> lines = Ui.wrap(s, 210, 5);
        int w = 0;
        for (String l : lines) w = Math.max(w, Ui.w(l));
        w += 20;
        int h = lines.size() * 10 + 10;
        int x = Math.max(4, Math.min(width - w - 4, mx + 10)), y = my + 14 + h > height - 4 ? my - h - 6 : my + 14;
        Ui.sheet(g, x, y, w, h, 11);
        for (int i = 0; i < lines.size(); i++) Ui.text(g, font, lines.get(i), x + 10, y + 6 + i * 10, Theme.TEXT, false);
    }

    private void renderScrollbar(Gfx g) {
        int max = maxScroll();
        if (max <= 0) return;
        int top = viewTop() + 2, h = viewH() - 4;
        int th = Math.max(18, (int) (h * (viewH() / (float) (contentH + 8))));
        int ty = top + (int) ((h - th) * (scroll / max));
        boolean hov = mouseX >= cx + cw + 2 && mouseX < cx + cw + 12 && mouseY >= top && mouseY < top + h;
        float hv = anim("scrollbar", hov ? 1 : 0);
        Ui.round(g, cx + cw + 6, ty, 3 + Math.round(hv), th, 2, Theme.lerp(0x50FFFFFF, Theme.ACCENT2, hv));
    }

    private List<Page> groupPages(int gi) {
        List<Page> items = new ArrayList<>();
        for (Page p : Page.values()) if (p.group == gi && (p != Page.LITEMATICA || litTab)) items.add(p);
        return items;
    }

    /** A weight on a spring: glides to its target and settles. */
    private float spring(float[] v, float target, float stiff, float damp) {
        if (v[0] < 0 || !Anim.enabled()) { v[0] = target; v[1] = 0; }
        float d = Math.min(0.05f, dt * Anim.speed()) / 5;
        for (int i = 0; i < 5; i++) { v[1] += ((target - v[0]) * stiff - v[1] * damp) * d; v[0] += v[1] * d; }
        return v[0];
    }

    private Page dockHover;
    private float dockHoverY;

    /** Column of round icons left of the page. */
    private void renderDock(Gfx g) {
        List<Page> a = groupPages(0), b = groupPages(1);
        int n = a.size() + b.size();
        float pitch = Math.min(32, (ph - 20f) / (n + 0.4f)), gap = pitch * 0.4f, h = n * pitch + gap + 10, top = (height - h) / 2f;
        float in = Ui.easeOutCubic(Anim.progress(opened, 420));
        float x = dockX - (1 - in) * 18;
        Ui.pane(x, top, DOCK, h, DOCK / 2f).tint(Theme.PANEL).veil(0);
        float size = Math.min(26, pitch - 1), y = top + 5;
        List<Page> all = new ArrayList<>(a);
        all.addAll(b);
        float sel = -1;
        for (int i = 0; i < n; i++) if (all.get(i) == page) sel = y + i * pitch + (i >= a.size() ? gap : 0) + pitch / 2;
        if (sel >= 0) {
            float d1 = spring(dropA, sel - top, 260, 21) + top, d2 = spring(dropB, sel - top, 120, 17) + top, mid = x + DOCK / 2f, s2 = size * 0.8f;
            int tint = Theme.alpha(Theme.lerp(Theme.ACCENT, Theme.ACCENT2, 0.2f), 0.72f);
            Ui.pane(mid - size / 2, d1 - size / 2, size, size, size / 2).tint(tint).glow(0.12f).shadow(0).group(1);
            Ui.pane(mid - s2 / 2, d2 - s2 / 2, s2, s2, s2 / 2).tint(tint).shadow(0).group(1);
        }
        if (!Gfx.silent) Ui.rect(g, Math.round(x) + 11, Math.round(y + a.size() * pitch + gap / 2), DOCK - 22, 1, 0x38FFFFFF);
        dockHover = null;
        for (int i = 0; i < n; i++) {
            Page p = all.get(i);
            float iy = y + i * pitch + (i >= a.size() ? gap : 0), mid = iy + pitch / 2;
            boolean hov = hot(dockX, Math.round(iy), DOCK, Math.round(pitch));
            float hv = anim("nav" + p.ordinal(), hov ? 1 : 0), on = anim("navOn" + p.ordinal(), p == page ? 1 : 0);
            float pop = p == page ? (float) Math.sin(Math.PI * Anim.progress(pageAt, 380)) * 2.5f : 0;
            Ui.icon(g, p.icon, x + DOCK / 2f, mid, size * 0.56f + hv * 1.8f + pop, Theme.lerp(Theme.MUTED, 0xFFFFFFFF, Math.max(hv, on)), 0);
            if (hov) { dockHover = p; dockHoverY = mid; }
            if (p == Page.JOBS && !JobManager.active().isEmpty()) {
                float pulse = 0.7f + 0.3f * (float) Math.sin(System.currentTimeMillis() / 250.0);
                Ui.circle(g, Math.round(x + DOCK / 2f + size * 0.34f), Math.round(mid - size * 0.3f), 3, Theme.alpha(Theme.WARN, pulse));
            }
            hit(dockX, Math.round(iy), DOCK, Math.round(pitch), () -> { Widgets.clickSound(); go(p); });
        }
    }

    /** Name of the page under the mouse, in a bubble that slides out of the dock. */
    private void renderDockLabel(Gfx g) {
        Page p = dockHover;
        float v = anim("dockLabel", p == null || p == page ? 0 : 1);
        if (p == null || p == page || v < 0.03f) return;
        float old = Ui.alpha;
        Ui.alpha *= v;
        int w = Ui.w(p.label) + 22, x = dockX + DOCK + 4 - Math.round(6 * (1 - v)), y = Math.round(dockHoverY) - 10;
        Ui.sheet(g, x, y, w, 20, 10);
        Ui.text(g, font, p.label, x + 11, y + 6, Theme.TEXT, false);
        Ui.alpha = old;
    }

    private void renderTopBar(Gfx g) {
        int y = py + 11;
        float pa = Ui.easeOutCubic(Anim.progress(pageAt, 280));
        float old = Ui.alpha;
        Ui.alpha *= pa;
        int slide = (int) ((1 - pa) * 8);
        Ui.icon(g, page.icon, cx + 9 + slide, y + 11, 17, Theme.lerp(Theme.ACCENT2, 0xFFFFFFFF, 0.25f), 0);
        Ui.textScaled(g, font, page.label, cx + 24 + slide, y + 1, 1.4f, Theme.TEXT, true);
        int right = px + pw - 38;
        ibtn(g, "close", right, y, 22, 22, "✕", Widgets.Style.GHOST, true, this::onClose);
        right -= 26;
        ibtn(g, "find", right, y, 22, 22, "⌕", Widgets.Style.GHOST, true, this::openQuick);
        right -= musicW + 4;
        renderMusic(g, right, y, musicW, 22);
        right -= 6;
        int room = (isLib(page) ? px + pw - 62 - musicW - 156 : right) - cx - 30;
        if (isLib(page)) {
            searchField.moveBox(px + pw - 62 - musicW - 156 - 4, py + 12);
            drawWidget(searchField, g, mouseX, mouseY, 0);
        } else {
            boolean sp = minecraft.getSingleplayerServer() != null;
            int x = right;
            x = statusChip(g, x, y + 6, sp ? "Singleplayer" : "Server", sp ? Theme.GOOD : Theme.ACCENT2);
            if (!sp) x = statusChip(g, x, y + 6, Cmd.isOp() ? "OP" : "no OP", Cmd.isOp() ? Theme.GOOD : Theme.WARN);
            if (!sp && Cmd.worldEdit()) x = statusChip(g, x, y + 6, Cmd.fawe() ? "FAWE" : "WorldEdit", Theme.ACCENT2);
            room = x - cx - 30;
        }
        Ui.text(g, font, Ui.clip(font, page.sub, room), cx + 24 + slide, y + 14, Theme.DIM, false);
        Ui.alpha = old;
    }

    /** What is playing, with moving bars; click to pause, arrow for the next track. */
    private void renderMusic(Gfx g, int x, int y, int w, int h) {
        boolean on = MenuMusic.playing();
        Runnable flip = () -> {
            NmConfig c = NmConfig.get();
            c.music = !c.music;
            NmConfig.save();
            MenuMusic.restart();
            if (page == Page.AUDIO) refresh();
        };
        if (w < 60) { ibtn(g, "music", x, y, w, h, "♫", Widgets.Style.GHOST, true, flip); return; }
        float hv = anim("music", hot(x, y, w - 20, h) ? 1 : 0);
        Ui.pane(x, y, w, h, h / 2f).tint(Theme.lerp(0x14FFFFFF, 0x30FFFFFF, hv)).shadow(0.3f);
        long t = System.currentTimeMillis();
        for (int i = 0; i < 4; i++) {
            float v = anim("mq" + i, on ? 0.3f + 0.7f * (float) Math.abs(Math.sin(t / (430.0 - i * 60) + i * 1.3)) : 0.2f);
            int bh = Math.max(2, Math.round(9 * v));
            Ui.rect(g, x + 10 + i * 3, y + 16 - bh, 2, bh, Theme.lerp(Theme.ACCENT2, 0xFFFFFFFF, 0.3f));
        }
        Ui.text(g, font, Ui.clip(font, on ? MenuMusic.nowPlaying() : "Music off", w - 50), x + 26, y + 7, Theme.MUTED, false);
        hit(x, y, w - 20, h, () -> { Widgets.clickSound(); flip.run(); });
        float nv = anim("musicNext", hot(x + w - 20, y, 20, h) ? 1 : 0);
        Ui.icon(g, '⏭', x + w - 13, y + h / 2f, 9 + nv, Theme.lerp(Theme.DIM, 0xFFFFFFFF, nv), 0);
        hit(x + w - 20, y, 20, h, () -> { Widgets.clickSound(); MenuMusic.skip(); });
    }

    private int statusChip(Gfx g, int right, int y, String s, int color) {
        int w = Ui.w(s) + 22;
        int x = right - w;
        Ui.round(g, x, y - 3, w, 15, 7, 0x60080C1C);
        Ui.circle(g, x + 9, y + 4, 2, color);
        Ui.text(g, font, s, x + 15, y + 1, Theme.TEXT, false);
        return x - 4;
    }

    private void renderMenu(Gfx g) {
        CtxMenu m = menu;
        layer = 1;
        int w = 0;
        for (String s : m.items) if (s != null) w = Math.max(w, Ui.w(s));
        w += 24;
        int h = 10;
        for (String s : m.items) h += s == null ? 7 : 16;
        int x = Math.min(m.x, width - w - 6), y = Math.min(m.y, height - h - 6);
        float a = Ui.easeOutCubic(Anim.progress(m.at, 160));
        float old = Ui.alpha;
        Ui.alpha *= a;
        g.push();
        g.translate(x, y);
        g.scale(0.92f + 0.08f * a, 0.92f + 0.08f * a);
        g.translate(-x, -y);
        Ui.shadow(g, x, y + 2, w, h, 8, 0x77000000);
        Ui.sheet(g, x, y, w, h, 14);
        int iy = y + 5;
        for (int i = 0; i < m.items.size(); i++) {
            String s = m.items.get(i);
            if (s == null) { Ui.rect(g, x + 8, iy + 3, w - 16, 1, 0x20FFFFFF); iy += 7; continue; }
            boolean hov = hot(x + 3, iy, w - 6, 16);
            float hv = anim("menu" + i + s, hov ? 1 : 0);
            if (hv > 0.01f) Ui.pane(x + 4, iy, w - 8, 16, 8).tint(Theme.alpha(Theme.ACCENT, 0.8f * hv)).shadow(0).bend(0.5f * hv).edge(0x01FFFFFF);
            if (hv > 0.01f) Ui.round(g, x + 4, iy, w - 8, 16, 8, Theme.alpha(0x20FFFFFF, hv));
            int c = m.colors.get(i);
            Ui.text(g, font, s, x + 12, iy + 4, Theme.lerp(c, 0xFFFFFFFF, hv), false);
            Runnable r = m.actions.get(i);
            hit(x + 3, iy, w - 6, 16, () -> { menu = null; Widgets.clickSound(); r.run(); });
            iy += 16;
        }
        g.pop();
        Ui.alpha = old;
        layer = 0;
    }

    private void renderModal(Gfx g, int mx, int my, float pt) {
        Modal m = modal;
        layer = 2;
        float a = Ui.easeOutCubic(Anim.progress(m.at, 220));
        float old = Ui.alpha;
        Ui.alpha *= a;
        Ui.pane(px, py, pw, ph, 22).tint(0xA0060814).veil(0).bend(0.3f);
        Ui.cover(g, px, py, pw, ph, 22);
        if (m.find != null) { renderPicker(g, m, mx, my, pt); Ui.alpha = old; layer = 0; return; }
        int w = Math.min(300, pw - 40);
        List<String> lines = Ui.wrap(m.body == null ? "" : m.body, w - 36, 6);
        int h = 44 + lines.size() * 10 + (m.field != null ? 30 : 0) + 38;
        int x = px + (pw - w) / 2, y = py + (ph - h) / 2;
        float sc = 0.9f + 0.1f * Ui.easeOutBack(Anim.progress(m.at, 300));
        g.push();
        g.translate(x + w / 2f, y + h / 2f);
        g.scale(sc, sc);
        g.translate(-(x + w / 2f), -(y + h / 2f));
        Ui.pane(x, y, w, h, 20).tint(0x26FFFFFF).edge(0x40FFFFFF);
        Ui.textScaled(g, font, Ui.clip(font, m.title, (int) ((w - 36) / 1.3f)), x + 18, y + 15, 1.25f, Theme.TEXT, false);
        int ty = y + 34;
        for (String l : lines) { Ui.text(g, font, l, x + 18, ty, Theme.MUTED, false); ty += 10; }
        if (m.field != null) {
            m.field.moveBox(x + 16, ty + 4);
            drawWidget(m.field, g, mx, my, pt);
        }
        int bx = x + w - 16;
        for (int i = m.labels.size() - 1; i >= 0; i--) {
            String lbl = m.labels.get(i);
            int bw = Math.max(70, Ui.w(lbl) + 20);
            bx -= bw;
            Runnable r = m.actions.get(i);
            ibtn(g, "modal" + i, bx, y + h - 34, bw, 20, lbl, m.styles.get(i), true, () -> { closeModal(); if (r != null) r.run(); });
            bx -= 6;
        }
        g.pop();
        Ui.alpha = old;
        layer = 0;
    }

    // ------------------------------------------------------------------ quick search

    private void openPicker(String title, String hint, java.util.function.Function<String, List<Pick>> find) {
        Modal m = new Modal();
        m.title = title;
        m.find = find;
        m.found = find.apply("");
        m.field = new Widgets.Field(0, 0, Math.min(340, pw - 60), 24, hint, "", "⌕", s -> { m.found = find.apply(s.toLowerCase(Locale.ROOT).trim()); m.sel = m.at0 = 0; });
        openModal(m);
    }

    /** Ctrl+K: pages, actions, schematics and areas in one list. */
    private void openQuick() {
        List<Pick> all = new ArrayList<>();
        for (Page p : Page.values()) if (p != Page.LITEMATICA || litTab) all.add(new Pick(p.icon, p.label, "Page · " + p.sub, () -> go(p)));
        NmConfig c = NmConfig.get();
        if (Actions.placement != null) {
            all.add(new Pick('☾', "Paste " + Actions.placement.name, "Action", () -> { if (Actions.paste(null) != null) go(Page.JOBS); else refresh(); }));
            all.add(new Pick('⌖', "Move placement to me", "Action", () -> { Actions.placement.origin = minecraft.player.blockPosition(); refresh(); }));
            all.add(new Pick('⟳', "Rotate placement", "Action", () -> Actions.placement.rotate(Rotation.CLOCKWISE_90)));
            all.add(new Pick('✔', "Verify placement", "Action", () -> { Actions.verify(); go(Page.JOBS); }));
            all.add(new Pick('▤', "Count materials", "Action", () -> { loadMaterials(); go(Page.TOOLS); }));
            all.add(new Pick('✕', "Unload placement", "Action", () -> { Actions.unload(); refresh(); }));
        }
        if (UndoStack.size() > 0) all.add(new Pick('↶', "Undo last paste", "Action", () -> { Actions.undo(); refresh(); }));
        all.add(new Pick('◉', c.ghost ? "Hide ghost blocks" : "Show ghost blocks", "Action", () -> { dev.nightmatica.input.Keys.toggleGhost(); refresh(); }));
        all.add(new Pick('⌸', "Open schematics folder", "Action", () -> Actions.openFolder(Nightmatica.schematicsDir())));
        for (Areas.Area a : Areas.here()) all.add(new Pick('⚑', a.name, "Area · " + Fmt.dims(a.sizeX(), a.sizeY(), a.sizeZ()), () -> { Areas.select(a); refresh(); }));
        for (Library.Source src : Library.Source.values()) for (Library.Entry e : Library.scanCached(src))
            all.add(new Pick('▣', e.name(), "Load · " + e.format().ext + " · " + src.label, () -> { Actions.load(e.path(), NmConfig.get().loadAtOriginal); go(Page.PLACEMENT); }));
        openPicker("Quick search", "Pages, actions, schematics, areas...", q -> {
            if (q.isEmpty()) return all;
            List<Pick> l = new ArrayList<>();
            for (Pick p : all) if (matches(q, p.label + " " + p.sub)) l.add(p);
            l.sort(Comparator.comparingInt(p -> p.label.toLowerCase(Locale.ROOT).startsWith(q) ? 0 : p.label.toLowerCase(Locale.ROOT).contains(q) ? 1 : 2));
            return l;
        });
    }

    private static final int PICK_H = 22;
    private int pickRows() { return Math.max(3, Math.min(9, (ph - 110) / PICK_H)); }

    private void renderPicker(Gfx g, Modal m, int mx, int my, float pt) {
        int w = Math.min(364, pw - 36), rows = pickRows(), h = 62 + rows * PICK_H + 20;
        int x = px + (pw - w) / 2, y = py + (ph - h) / 2 - Math.round(8 * (1 - Ui.easeOutCubic(Anim.progress(m.at, 260))));
        Ui.pane(x, y, w, h, 20).tint(0x22FFFFFF).edge(0x40FFFFFF);
        Ui.text(g, font, Ui.clip(font, m.title, w - 30), x + 15, y + 12, Theme.TEXT, false);
        m.field.moveBox(x + (w - Math.min(340, pw - 60)) / 2, y + 26);
        drawWidget(m.field, g, mx, my, pt);
        m.sel = Math.max(0, Math.min(m.found.size() - 1, m.sel));
        if (m.sel < m.at0) m.at0 = m.sel;
        if (m.sel >= m.at0 + rows) m.at0 = m.sel - rows + 1;
        m.at0 = Math.max(0, Math.min(Math.max(0, m.found.size() - rows), m.at0));
        int iy = y + 56;
        if (m.found.isEmpty()) Ui.textCentered(g, font, "Nothing found", x + w / 2, iy + rows * PICK_H / 2 - 4, Theme.MUTED);
        for (int i = m.at0; i < Math.min(m.found.size(), m.at0 + rows); i++, iy += PICK_H) {
            Pick p = m.found.get(i);
            final int fi = i;
            boolean hov = hot(x + 8, iy, w - 16, PICK_H - 1);
            float v = anim("pick" + (i - m.at0), m.sel == i ? 1 : hov ? 0.5f : 0);
            if (v > 0.01f) Ui.pane(x + 9, iy, w - 18, PICK_H - 1, 10).tint(Theme.alpha(Theme.ACCENT, 0.6f * v)).shadow(0);
            Ui.icon(g, p.icon, x + 22, iy + 10.5f, 11 + v, Theme.lerp(Theme.MUTED, 0xFFFFFFFF, v), 0);
            String sub = Ui.clip(font, p.sub, w / 3);
            Ui.text(g, font, sub, x + w - 18 - Ui.w(sub), iy + 7, Theme.DIM, false);
            Ui.text(g, font, Ui.clip(font, p.label, w - 66 - Ui.w(sub)), x + 34, iy + 7, Theme.TEXT, false);
            hit(x + 8, iy, w - 16, PICK_H - 1, () -> { Widgets.clickSound(); m.sel = fi; runPick(m); });
        }
        Ui.text(g, font, Ui.clip(font, "Enter picks · arrows move · Esc closes", w - 30), x + 15, y + h - 15, Theme.DIM, false);
    }

    private void runPick(Modal m) {
        if (m.sel < 0 || m.sel >= m.found.size()) return;
        Pick p = m.found.get(m.sel);
        closeModal();
        p.run.run();
    }

    // ------------------------------------------------------------------ input

    /** Text box in which the mouse is held down. */
    private Widgets.Field typing;

    private boolean clickText(Widgets.Field f, double mx, double my, int button) {
        boolean used = click(f, mx, my, button);
        f.caret(mx, false);
        typing = f;
        return used;
    }

    private int topLayer() { return modal != null || viewer != null ? 2 : menu != null ? 1 : 0; }

    @Override
    protected boolean mouseDown(double mx, double my, int button, boolean dbl) {
        if (closingAt != 0) return true;
        if (NmConfig.get().clickSparkles) particles.burst(mx, my, Theme.ACCENT2, 9);
        int top = topLayer();
        if (modal != null && modal.field != null && modal.field.isMouseOver(mx, my)) {
            setFocused(modal.field);
            return clickText(modal.field, mx, my, button);
        }
        boolean right = button == 1;
        for (int i = lastHits.size() - 1; i >= 0; i--) {
            Hit h = lastHits.get(i);
            if (h.layer != top) continue;
            if (mx >= h.x && mx < h.x + h.w && my >= h.y && my < h.y + h.h) {
                Runnable r = right ? h.right : h.left;
                if (r == null) continue;
                r.run();
                return true;
            }
        }
        if (top == 1) { menu = null; return true; }
        if (top == 2) return true;
        if (isLib(page) && searchField.isMouseOver(mx, my)) {
            setFocused(searchField);
            return clickText(searchField, mx, my, button);
        }
        searchField.setFocused(false);
        boolean inContent = mx >= cx - 8 && mx < cx + cw + 8 && my >= viewTop() && my < cy + ch;
        if (inContent) {
            boolean used = baseMouseDown(mx, my, button);
            if (getFocused() instanceof Widgets.Field f && f.isMouseOver(mx, my)) { f.caret(mx, false); typing = f; }
            return used;
        }
        setFocused(null);
        return false;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        if (modal != null && modal.find != null) {
            int rows = pickRows(), max = Math.max(0, modal.found.size() - rows);
            modal.at0 = Math.max(0, Math.min(max, modal.at0 - (int) Math.signum(sy) * 2));
            modal.sel = Math.max(modal.at0, Math.min(modal.at0 + rows - 1, modal.sel));
            return true;
        }
        if (modal != null || closingAt != 0) return true;
        if (viewer != null) { bigView.zoom(sy); return true; }
        if (menu != null) menu = null;
        if (selected != null && isLib(page) && mx >= dvX && mx < dvX + dvW && my >= dvY && my < dvY + dvH) { drawerView.zoom(sy); return true; }
        if (mx >= cx - 8 && mx < cx + cw + 12 && my >= viewTop() && my < cy + ch) {
            scrollTarget = Math.max(0, Math.min(maxScroll(), scrollTarget - (float) sy * 28));
            return true;
        }
        return super.mouseScrolled(mx, my, sx, sy);
    }

    @Override
    protected boolean keyDown(int k, int scan, int mods) {
        if (modal != null) {
            if (k == InputConstants.KEY_ESCAPE) { closeModal(); return true; }
            if (modal.find != null) {
                if (k == InputConstants.KEY_DOWN) { modal.sel++; return true; }
                if (k == InputConstants.KEY_UP) { modal.sel--; return true; }
                if (k == InputConstants.KEY_RETURN || k == InputConstants.KEY_NUMPADENTER) { runPick(modal); return true; }
            }
            if (k == InputConstants.KEY_RETURN || k == InputConstants.KEY_NUMPADENTER) {
                Runnable r = modal.actions.isEmpty() ? null : modal.actions.get(0);
                closeModal();
                if (r != null) r.run();
                return true;
            }
            if (modal.field != null) return key(modal.field, k, scan, mods);
            return true;
        }
        if (k == InputConstants.KEY_K && (mods & InputConstants.MOD_CONTROL) != 0) { viewer = null; openQuick(); return true; }
        if (viewer != null) {
            if (k == InputConstants.KEY_ESCAPE) { viewer = null; return true; }
            if (k == InputConstants.KEY_R) { bigView.reset(); return true; }
            return true;
        }
        if (menu != null && k == InputConstants.KEY_ESCAPE) { menu = null; return true; }
        if (k == InputConstants.KEY_F && (mods & InputConstants.MOD_CONTROL) != 0) {
            go(Page.LIBRARY);
            setFocused(searchField);
            searchField.setFocused(true);
            return true;
        }
        if (isLib(page) && searchField.isFocused()) {
            if (k == InputConstants.KEY_ESCAPE) { searchField.setFocused(false); setFocused(null); return true; }
            return key(searchField, k, scan, mods);
        }
        if (getFocused() == null) {
            if (k == InputConstants.KEY_TAB) {
                List<Page> all = new ArrayList<>();
                for (Page p : Page.values()) if (p != Page.LITEMATICA || litTab) all.add(p);
                int cur = Math.max(0, all.indexOf(page));
                go(all.get((cur + ((mods & MOD_SHIFT) != 0 ? all.size() - 1 : 1)) % all.size()));
                return true;
            }
            if (k == InputConstants.KEY_BACKSPACE) { back(); return true; }
        }
        return baseKeyDown(k, scan, mods);
    }

    @Override
    protected boolean typed(int cp, int mods) {
        if (modal != null) return modal.field != null && chr(modal.field, cp, mods);
        if (isLib(page) && searchField.isFocused()) return chr(searchField, cp, mods);
        return baseTyped(cp, mods);
    }

    @Override
    protected boolean mouseDrag(double mx, double my, int button, double dx, double dy) {
        if (dragging != null) { dragging.drag(dx, dy); return true; }
        if (typing != null) { typing.caret(mx, true); return true; }
        return baseMouseDrag(mx, my, button, dx, dy);
    }

    @Override
    protected boolean mouseUp(double mx, double my, int button) {
        typing = null;
        if (dragging != null) { dragging = null; return true; }
        return baseMouseUp(mx, my, button);
    }

    @Override
    public void tick() {
        super.tick();
        // pick up files that finished saving / converting while the library is open
        ++ticks;
        if (isLib(page) && ticks % 50 == 0) filter();
    }
}
