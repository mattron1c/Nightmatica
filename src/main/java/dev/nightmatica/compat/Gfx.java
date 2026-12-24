package dev.nightmatica.compat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;
//#if MC >= 260100
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
//#else
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
//#endif
//#if MC >= 12106
import net.minecraft.client.renderer.RenderPipelines;
//#else
import com.mojang.math.Axis;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.RenderType;
//#endif

/** 2D drawing that looks and behaves the same on every supported Minecraft version. */
public final class Gfx {
    //#if MC >= 260100
    public final GuiGraphicsExtractor raw;
    public Gfx(GuiGraphicsExtractor raw) { this.raw = raw; }
    //#else
    public final GuiGraphics raw;
    public Gfx(GuiGraphics raw) { this.raw = raw; }
    //#endif

    // ---- the glass pass ----

    /** While true nothing is drawn: the menu lays itself out once just to find out where its glass goes. */
    public static boolean silent;
    /** Where drawing currently lands on the screen: {offset x, offset y, scale}. Turning is not tracked. */
    private static float ox, oy, sc = 1;
    private static final java.util.ArrayDeque<float[]> STACK = new java.util.ArrayDeque<>();

    public static void reset() { STACK.clear(); ox = oy = 0; sc = 1; }
    public static float screenX(float x) { return ox + x * sc; }
    public static float screenY(float y) { return oy + y * sc; }
    public static float screenScale() { return sc; }

    public int guiWidth() { return raw.guiWidth(); }

    // ---- shapes ----

    public void fill(int x0, int y0, int x1, int y1, int argb) { if (silent) return; raw.fill(x0, y0, x1, y1, argb); }

    /** Top-to-bottom gradient. */
    public void fillGradient(int x0, int y0, int x1, int y1, int top, int bottom) { if (silent) return; raw.fillGradient(x0, y0, x1, y1, top, bottom); }

    /** Left-to-right gradient: the vertical one drawn sideways, so it is perfectly smooth. */
    public void fillGradientH(int x0, int y0, int x1, int y1, int left, int right) {
        if (silent) return;
        push();
        translate(x0, y1);
        rotate((float) (-Math.PI / 2));
        raw.fillGradient(0, 0, y1 - y0, x1 - x0, left, right);
        pop();
    }

    /** Draws the texture region (u, v, uw, vh) of a (tw x th) texture into (x, y, w, h), tinted. */
    public void blit(Identifier tex, int x, int y, float u, float v, int w, int h, int uw, int vh, int tw, int th, int argb) {
        if (silent) return;
        //#if MC >= 12106
        raw.blit(RenderPipelines.GUI_TEXTURED, tex, x, y, u, v, w, h, uw, vh, tw, th, argb);
        //#elseif MC >= 12102
        raw.blit(RenderType::guiTextured, tex, x, y, u, v, w, h, uw, vh, tw, th, argb);
        //#else
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        raw.setColor(((argb >> 16) & 255) / 255f, ((argb >> 8) & 255) / 255f, (argb & 255) / 255f, (argb >>> 24) / 255f);
        raw.blit(tex, x, y, w, h, u, v, uw, vh, tw, th);
        raw.setColor(1f, 1f, 1f, 1f);
        //#endif
    }

    // ---- text ----

    public void drawString(Font f, String s, int x, int y, int argb, boolean shadow) {
        if (silent) return;
        //#if MC >= 260100
        raw.text(f, s, x, y, argb, shadow);
        //#else
        raw.drawString(f, s, x, y, argb, shadow);
        //#endif
    }

    public void drawString(Font f, FormattedCharSequence s, int x, int y, int argb, boolean shadow) {
        if (silent) return;
        //#if MC >= 260100
        raw.text(f, s, x, y, argb, shadow);
        //#else
        raw.drawString(f, s, x, y, argb, shadow);
        //#endif
    }

    public void tooltip(Font f, List<FormattedCharSequence> lines, int mx, int my) {
        if (silent) return;
        //#if MC >= 12106
        raw.setTooltipForNextFrame(f, lines, mx, my);
        //#else
        var s = Minecraft.getInstance().screen;
        if (s != null) s.setTooltipForNextRenderPass(lines);
        //#endif
    }

    public void face(LocalPlayer p, int x, int y, int size) {
        if (silent) return;
        //#if MC >= 260100
        PlayerFaceExtractor.extractRenderState(raw, p.getSkin(), x, y, size);
        //#else
        PlayerFaceRenderer.draw(raw, p.getSkin(), x, y, size);
        //#endif
    }

    // ---- transforms ----

    public void push() {
        STACK.push(new float[]{ox, oy, sc});
        if (silent) return;
        //#if MC >= 12106
        raw.pose().pushMatrix();
        //#else
        raw.pose().pushPose();
        //#endif
    }

    public void pop() {
        float[] o = STACK.isEmpty() ? new float[]{0, 0, 1} : STACK.pop();
        ox = o[0]; oy = o[1]; sc = o[2];
        if (silent) return;
        //#if MC >= 12106
        raw.pose().popMatrix();
        //#else
        raw.pose().popPose();
        //#endif
    }

    public void translate(float x, float y) {
        ox += x * sc; oy += y * sc;
        if (silent) return;
        //#if MC >= 12106
        raw.pose().translate(x, y);
        //#else
        raw.pose().translate(x, y, 0f);
        //#endif
    }

    public void scale(float x, float y) {
        sc *= x;
        if (silent) return;
        //#if MC >= 12106
        raw.pose().scale(x, y);
        //#else
        raw.pose().scale(x, y, 1f);
        //#endif
    }

    public void rotate(float rad) {
        if (silent) return;
        //#if MC >= 12106
        raw.pose().rotate(rad);
        //#else
        raw.pose().mulPose(Axis.ZP.rotation(rad));
        //#endif
    }

    // ---- clipping & layers ----

    public void enableScissor(int x0, int y0, int x1, int y1) {
        if (silent) return;
        //#if MC < 12104
        // these versions ignore the current transform when clipping
        var m = raw.pose().last().pose();
        var a = m.transformPosition(x0, y0, 0f, new org.joml.Vector3f());
        var b = m.transformPosition(x1, y1, 0f, new org.joml.Vector3f());
        raw.enableScissor((int) Math.floor(a.x), (int) Math.floor(a.y), (int) Math.ceil(b.x), (int) Math.ceil(b.y));
        //#else
        raw.enableScissor(x0, y0, x1, y1);
        //#endif
    }

    public void disableScissor() { if (silent) return; raw.disableScissor(); }

    /** Everything drawn after this is on top of everything before. */
    public void layer() {
        if (silent) return;
        //#if MC >= 12106
        raw.nextStratum();
        //#else
        raw.flush();
        raw.pose().translate(0f, 0f, 20f); // until the enclosing pop()
        //#endif
    }
}
