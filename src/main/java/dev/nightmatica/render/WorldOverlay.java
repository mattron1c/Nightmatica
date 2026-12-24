package dev.nightmatica.render;

import dev.nightmatica.Actions;
import dev.nightmatica.NmConfig;
import dev.nightmatica.compat.MC;
import dev.nightmatica.paste.Placement;
import dev.nightmatica.selection.Selection;
import dev.nightmatica.util.Fmt;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
//#if MC >= 12111
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.AABB;
//#else
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
//#endif
//#if MC < 12111 && MC >= 12109
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
//#elseif MC < 12109
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
//#endif

/**
 * Draws the selection and the placement boxes, with their side lengths written on the edges.
 * 1.21.11 and newer use Minecraft's own gizmos (proper line widths, labels visible through walls);
 * older versions draw lines and quads directly.
 */
public final class WorldOverlay {
    private WorldOverlay() {}

    private static Vec3 cam = Vec3.ZERO;

    //#if MC >= 12111
    private static boolean perFrame = true;

    /**
     * Shapes are handed over with every frame. Handing them over once per tick looks the same, except while a
     * server has its ticks frozen: then the game neither shows nor forgets them, and they pile up.
     */
    public static void register() {
        //#if MC >= 260100
        net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents.END_EXTRACTION.register(ctx -> frame());
        //#else
        net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents.END_EXTRACTION.register(ctx -> frame());
        //#endif
    }

    private static void frame() {
        if (!perFrame) return;
        try { draw(); }
        catch (Throwable t) {
            perFrame = false;
            dev.nightmatica.Nightmatica.LOG.warn("Drawing boxes per frame does not work here, going back to once per tick", t);
        }
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (!perFrame && mc.level != null && mc.level.tickRateManager().runsNormally()) draw();
    }

    private static void draw() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || MC.hideGui()) return;
        cam = mc.player.getEyePosition();
        drawAll();
    }

    private static void box(double x0, double y0, double z0, double x1, double y1, double z1, int color, float faceAlpha, float width) {
        AABB b = new AABB(x0, y0, z0, x1, y1, z1);
        Gizmos.cuboid(b, faceAlpha > 0 ? GizmoStyle.strokeAndFill(color, width, withAlpha(color, faceAlpha)) : GizmoStyle.stroke(color, width));
    }

    private static void faces(double x0, double y0, double z0, double x1, double y1, double z1, int color) {
        Gizmos.cuboid(new AABB(x0, y0, z0, x1, y1, z1), GizmoStyle.fill(color));
    }

    private static void text(double x, double y, double z, String s, int color, float size) {
        double dist = Math.sqrt(cam.distanceToSqr(x, y, z));
        float scale = (float) Math.min(56, 0.4 * Math.max(1.0, dist / 9.0) * size * NmConfig.get().labelScale);
        Gizmos.billboardText(s, new Vec3(x, y, z), TextGizmo.Style.forColorAndCentered(color).withScale(scale)).setAlwaysOnTop();
    }
    //#else
    private static PoseStack ps;
    private static MultiBufferSource buffers;
    private static org.joml.Quaternionf orientation = new org.joml.Quaternionf();

    public static void tick() {}

    public static void register() {
        //#if MC >= 12109
        WorldRenderEvents.BEFORE_TRANSLUCENT.register(ctx -> render(ctx.matrices()));
        WorldRenderEvents.END_MAIN.register(ctx -> labels(ctx.matrices()));
        //#else
        WorldRenderEvents.BEFORE_DEBUG_RENDER.register(ctx -> render(ctx.matrixStack()));
        WorldRenderEvents.AFTER_TRANSLUCENT.register(ctx -> labels(ctx.matrixStack()));
        //#endif
    }

    private static void render(PoseStack stack) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || MC.hideGui()) return;
        var camera = mc.gameRenderer.getMainCamera();
        waiting.clear();
        cam = camera.getPosition();
        orientation = camera.rotation();
        ps = stack != null ? stack : new PoseStack();
        MultiBufferSource.BufferSource src = mc.renderBuffers().bufferSource();
        buffers = src;
        drawAll();
        src.endBatch();
        ps = null;
        buffers = null;
    }

    /** Labels wait until the water is drawn, otherwise it would cover them. */
    private static final java.util.List<Runnable> waiting = new java.util.ArrayList<>();

    private static void labels(PoseStack stack) {
        if (waiting.isEmpty()) return;
        MultiBufferSource.BufferSource src = Minecraft.getInstance().renderBuffers().bufferSource();
        ps = stack != null ? stack : new PoseStack();
        buffers = src;
        for (Runnable r : waiting) r.run();
        waiting.clear();
        src.endBatch();
        ps = null;
        buffers = null;
    }

    private static void line(VertexConsumer v, PoseStack.Pose p, float ax, float ay, float az, float bx, float by, float bz, int c) {
        float nx = bx - ax, ny = by - ay, nz = bz - az;
        float l = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (l < 1e-6f) return;
        nx /= l; ny /= l; nz /= l;
        v.addVertex(p, ax, ay, az).setColor(c).setNormal(p, nx, ny, nz);
        v.addVertex(p, bx, by, bz).setColor(c).setNormal(p, nx, ny, nz);
    }

    private static void box(double wx0, double wy0, double wz0, double wx1, double wy1, double wz1, int color, float faceAlpha, float width) {
        float x0 = (float) (wx0 - cam.x), y0 = (float) (wy0 - cam.y), z0 = (float) (wz0 - cam.z);
        float x1 = (float) (wx1 - cam.x), y1 = (float) (wy1 - cam.y), z1 = (float) (wz1 - cam.z);
        PoseStack.Pose p = ps.last();
        if (faceAlpha > 0) faces(wx0, wy0, wz0, wx1, wy1, wz1, withAlpha(color, faceAlpha));
        VertexConsumer v = buffers.getBuffer(RenderType.lines());
        line(v, p, x0, y0, z0, x1, y0, z0, color); line(v, p, x0, y1, z0, x1, y1, z0, color);
        line(v, p, x0, y0, z1, x1, y0, z1, color); line(v, p, x0, y1, z1, x1, y1, z1, color);
        line(v, p, x0, y0, z0, x0, y1, z0, color); line(v, p, x1, y0, z0, x1, y1, z0, color);
        line(v, p, x0, y0, z1, x0, y1, z1, color); line(v, p, x1, y0, z1, x1, y1, z1, color);
        line(v, p, x0, y0, z0, x0, y0, z1, color); line(v, p, x1, y0, z0, x1, y0, z1, color);
        line(v, p, x0, y1, z0, x0, y1, z1, color); line(v, p, x1, y1, z0, x1, y1, z1, color);
    }

    private static void faces(double wx0, double wy0, double wz0, double wx1, double wy1, double wz1, int c) {
        float x0 = (float) (wx0 - cam.x), y0 = (float) (wy0 - cam.y), z0 = (float) (wz0 - cam.z);
        float x1 = (float) (wx1 - cam.x), y1 = (float) (wy1 - cam.y), z1 = (float) (wz1 - cam.z);
        PoseStack.Pose p = ps.last();
        VertexConsumer q = buffers.getBuffer(RenderType.debugStructureQuads());
        quad(q, p, x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0, c);
        quad(q, p, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, c);
        quad(q, p, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, c);
        quad(q, p, x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0, c);
        quad(q, p, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, c);
        quad(q, p, x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1, c);
    }

    private static void quad(VertexConsumer q, PoseStack.Pose p, float ax, float ay, float az, float bx, float by, float bz,
                             float cx, float cy, float cz, float dx, float dy, float dz, int c) {
        q.addVertex(p, ax, ay, az).setColor(c);
        q.addVertex(p, bx, by, bz).setColor(c);
        q.addVertex(p, cx, cy, cz).setColor(c);
        q.addVertex(p, dx, dy, dz).setColor(c);
    }

    private static void text(double x, double y, double z, String s, int color, float size) {
        waiting.add(() -> textNow(x, y, z, s, color, size));
    }

    private static void textNow(double x, double y, double z, String s, int color, float size) {
        Font font = Minecraft.getInstance().font;
        double dist = Math.sqrt(cam.distanceToSqr(x, y, z));
        float scale = (float) Math.min(3.5, 0.025 * Math.max(1.0, dist / 9.0) * size * NmConfig.get().labelScale);
        ps.pushPose();
        ps.translate(x - cam.x, y - cam.y, z - cam.z);
        ps.mulPose(orientation);
        ps.scale(scale, -scale, scale);
        font.drawInBatch(s, -font.width(s) / 2f, -4, color, false, ps.last().pose(), buffers, Font.DisplayMode.SEE_THROUGH, 0x90100C1E, 0xF000F0);
        //#if MC < 12104
        // these versions paint the background over the letters, so the letters are drawn once more on top
        if (buffers instanceof net.minecraft.client.renderer.MultiBufferSource.BufferSource b) b.endBatch();
        font.drawInBatch(s, -font.width(s) / 2f, -4, color, false, ps.last().pose(), buffers, Font.DisplayMode.SEE_THROUGH, 0, 0xF000F0);
        //#endif
        ps.popPose();
    }
    //#endif

    // ------------------------------------------------------------------ shared

    private static void drawAll() {
        Minecraft mc = Minecraft.getInstance();
        NmConfig cfg = NmConfig.get();
        String dim = MC.dim(mc.level);
        float pulse = 0.75f + 0.25f * (float) Math.sin((System.currentTimeMillis() % 4000L) / 4000f * Math.PI * 2);
        if (cfg.renderSelection && dim.equals(Selection.dimension)) {
            if (Selection.complete()) {
                BlockPos a = Selection.min(), b = Selection.max();
                region(a, b, withAlpha(cfg.selectionColor, pulse), cfg.renderFaces ? 0.07f : 0f, 2.5f);
                if (cfg.renderLabels) labels(a, b, cfg.selectionColor, null);
            }
            if (Selection.pos1 != null) marker(Selection.pos1, 0xFFFF6B8A, "1");
            if (Selection.pos2 != null) marker(Selection.pos2, 0xFF6BB8FF, "2");
        }
        Placement pl = Actions.placement;
        if (pl != null && cfg.renderSelection) {
            BlockPos a = pl.min(), b = pl.max();
            region(a, b, withAlpha(cfg.placementColor, pulse), cfg.renderFaces ? 0.05f : 0f, 2.0f);
            marker(a, 0xFF6FD3FF, "⌂");
            if (cfg.renderLabels) labels(a, b, cfg.placementColor, pl.name + rotLabel(pl));
        }
        if (pl != null && cfg.ghost) for (int i = 0, n = Ghost.at.size(); i < n; i++) {
            long k = Ghost.at.getLong(i);
            int c = Ghost.color.getInt(i), x = BlockPos.getX(k), y = BlockPos.getY(k), z = BlockPos.getZ(k);
            if (c == 0) faces(x - 0.01, y - 0.01, z - 0.01, x + 1.01, y + 1.01, z + 1.01, withAlpha(0xFFFF3B52, 0.3f + 0.15f * pulse));
            else faces(x + 0.06, y + 0.06, z + 0.06, x + 0.94, y + 0.94, z + 0.94, withAlpha(c, 0.5f));
        }
        dev.nightmatica.paste.VerifyJob.Result vr = dev.nightmatica.paste.VerifyJob.last;
        if (vr != null && vr.dimension().equals(dim) && vr.total() > 0) {
            int[] budget = {400};
            marks(vr.missingAt(), withAlpha(0xFFFF5F7A, pulse), budget);
            marks(vr.wrongAt(), withAlpha(0xFFFFA24A, pulse), budget);
            marks(vr.extraAt(), withAlpha(0xFF5C8DFF, pulse), budget);
        }
    }

    /** Outlines verify mismatches within 48 blocks of the camera (bounded per frame). */
    private static void marks(LongArrayList list, int color, int[] budget) {
        double r2 = 48 * 48;
        for (int i = 0, n = list.size(); i < n && budget[0] > 0; i++) {
            long k = list.getLong(i);
            int x = BlockPos.getX(k), y = BlockPos.getY(k), z = BlockPos.getZ(k);
            if (cam.distanceToSqr(x + 0.5, y + 0.5, z + 0.5) > r2) continue;
            box(x + 0.03, y + 0.03, z + 0.03, x + 0.97, y + 0.97, z + 0.97, color, 0f, 2f);
            budget[0]--;
        }
    }

    private static String rotLabel(Placement p) {
        String r = switch (p.rotation) {
            case CLOCKWISE_90 -> " ⟳90°";
            case CLOCKWISE_180 -> " ⟳180°";
            case COUNTERCLOCKWISE_90 -> " ⟲90°";
            default -> "";
        };
        String m = switch (p.mirror) {
            case LEFT_RIGHT -> " ⇅";
            case FRONT_BACK -> " ⇄";
            default -> "";
        };
        return r + m;
    }

    private static int withAlpha(int c, float a) {
        return ((int) (Math.max(0, Math.min(1, a)) * 255) << 24) | (c & 0xFFFFFF);
    }

    private static void region(BlockPos a, BlockPos b, int color, float faceAlpha, float width) {
        double e = 0.004;
        box(a.getX() - e, a.getY() - e, a.getZ() - e, b.getX() + 1 + e, b.getY() + 1 + e, b.getZ() + 1 + e, color, faceAlpha, width);
    }

    private static void marker(BlockPos p, int color, String label) {
        double e = 0.02;
        box(p.getX() - e, p.getY() - e, p.getZ() - e, p.getX() + 1 + e, p.getY() + 1 + e, p.getZ() + 1 + e, color, 0f, 3f);
        text(p.getX() + 0.5, p.getY() + 1.6, p.getZ() + 0.5, label, color, 1.2f);
    }

    /**
     * One label per axis, on whichever of the four parallel edges is closest to the camera, so the numbers
     * are always on the side you are looking at.
     */
    private static void labels(BlockPos a, BlockPos b, int color, String title) {
        double x0 = a.getX(), y0 = a.getY(), z0 = a.getZ(), x1 = b.getX() + 1, y1 = b.getY() + 1, z1 = b.getZ() + 1;
        int sx = b.getX() - a.getX() + 1, sy = b.getY() - a.getY() + 1, sz = b.getZ() - a.getZ() + 1;
        double cxm = (x0 + x1) / 2, cym = (y0 + y1) / 2, czm = (z0 + z1) / 2;
        double off = 0.6;
        double[] best = nearestEdge(new double[][]{{cxm, y0, z0}, {cxm, y0, z1}, {cxm, y1, z0}, {cxm, y1, z1}});
        text(best[0], best[1] + (best[1] > cym ? off : -off), best[2] + (best[2] > czm ? off : -off), "X " + sx, 0xFFFF8FA3, 1f);
        best = nearestEdge(new double[][]{{x0, cym, z0}, {x0, cym, z1}, {x1, cym, z0}, {x1, cym, z1}});
        text(best[0] + (best[0] > cxm ? off : -off), best[1], best[2] + (best[2] > czm ? off : -off), "Y " + sy, 0xFF9CFF8F, 1f);
        best = nearestEdge(new double[][]{{x0, y0, czm}, {x0, y1, czm}, {x1, y0, czm}, {x1, y1, czm}});
        text(best[0] + (best[0] > cxm ? off : -off), best[1] + (best[1] > cym ? off : -off), best[2], "Z " + sz, 0xFF8FC8FF, 1f);
        String head = Fmt.dims(sx, sy, sz) + "  ·  " + Fmt.compact((long) sx * sy * sz) + " blocks";
        if (title != null) head = title + "  ·  " + head;
        text(cxm, y1 + 1.2, czm, head, 0xFF000000 | (color & 0xFFFFFF), 1.15f);
    }

    private static double[] nearestEdge(double[][] pts) {
        double[] best = pts[0];
        double bd = Double.MAX_VALUE;
        for (double[] p : pts) {
            double d = cam.distanceToSqr(p[0], p[1], p[2]);
            if (d < bd) { bd = d; best = p; }
        }
        return best;
    }
}
