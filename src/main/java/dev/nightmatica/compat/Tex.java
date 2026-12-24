package dev.nightmatica.compat;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
//#if MC >= 12111
import com.mojang.blaze3d.systems.RenderSystem;
//#endif
//#if MC >= 260300
import com.mojang.renderpearl.api.textures.FilterMode;
//#elseif MC >= 12111
import com.mojang.blaze3d.textures.FilterMode;
//#endif

/** Textures made at runtime. */
public final class Tex {
    private Tex() {}

    //#if MC >= 12111
    private static final class Linear extends DynamicTexture {
        Linear(String label, int w, int h) {
            super(() -> label, w, h, true);
            this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        }
        Linear(String label, NativeImage img) {
            super(() -> label, img);
            this.sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
        }
    }
    //#endif

    public static void pixel(NativeImage img, int x, int y, int argb) {
        //#if MC >= 12102
        img.setPixel(x, y, argb);
        //#else
        img.setPixelRGBA(x, y, (argb & 0xFF00FF00) | ((argb & 0xFF) << 16) | ((argb >> 16) & 0xFF));
        //#endif
    }

    private static void abgr(NativeImage img, int x, int y, int abgr) {
        //#if MC >= 12105
        img.setPixelABGR(x, y, abgr);
        //#elseif MC >= 12102
        img.setPixel(x, y, (abgr & 0xFF00FF00) | ((abgr & 0xFF) << 16) | ((abgr >> 16) & 0xFF));
        //#else
        img.setPixelRGBA(x, y, abgr);
        //#endif
    }

    /** Registers an image. {@code linear}: smooth scaling, for shapes and glows. */
    public static void register(Identifier id, String label, NativeImage img, boolean linear) {
        DynamicTexture t;
        //#if MC >= 12111
        t = linear ? new Linear(label, img) : new DynamicTexture(() -> label, img);
        //#elseif MC >= 12105
        t = new DynamicTexture(() -> label, img);
        if (linear) t.setFilter(true, false);
        //#else
        t = new DynamicTexture(img);
        if (linear) t.setFilter(true, false);
        //#endif
        Minecraft.getInstance().getTextureManager().register(id, t);
    }

    public static void release(Identifier id) { Minecraft.getInstance().getTextureManager().release(id); }

    /** A texture whose pixels are replaced every frame. */
    public static final class Live {
        public final Identifier id;
        public final int w, h;
        private final DynamicTexture tex;

        public Live(Identifier id, int w, int h) { this(id, w, h, false); }

        /** @param linear smooth scaling */
        public Live(Identifier id, int w, int h, boolean linear) {
            this.id = id; this.w = w; this.h = h;
            //#if MC >= 12111
            tex = linear ? new Linear("nightmatica live", w, h) : new DynamicTexture(() -> "nightmatica live", w, h, true);
            //#elseif MC >= 12105
            tex = new DynamicTexture(() -> "nightmatica live", w, h, true);
            if (linear) tex.setFilter(true, false);
            //#else
            tex = new DynamicTexture(w, h, true);
            if (linear) tex.setFilter(true, false);
            //#endif
            Minecraft.getInstance().getTextureManager().register(id, tex);
        }

        public void upload(int[] abgr) {
            NativeImage img = tex.getPixels();
            if (img == null) return;
            //#if MC >= 12105
            org.lwjgl.system.MemoryUtil.memIntBuffer(img.getPointer(), w * h).put(0, abgr, 0, w * h);
            //#else
            for (int y = 0, i = 0; y < h; y++) for (int x = 0; x < w; x++, i++) abgr(img, x, y, abgr[i]);
            //#endif
            tex.upload();
        }

        public void close() { release(id); }
    }
}
