package dev.nightmatica.gui;

import dev.nightmatica.compat.MC;
import dev.nightmatica.compat.Tex;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.resources.Identifier;

import java.util.LinkedHashMap;
import java.util.Map;

/** GPU textures for schematic previews (top-down maps), cached and released when unused. */
public final class Thumbs {
    private Thumbs() {}

    private static final Map<String, Identifier> CACHE = new LinkedHashMap<>(16, 0.75f, true);
    private static int counter;

    public static Identifier get(String key, int[] argb, int w, int h) {
        if (argb == null || w <= 0 || h <= 0 || argb.length < w * h) return null;
        Identifier id = CACHE.get(key);
        if (id != null) return id;
        NativeImage img = new NativeImage(w, h, false);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int c = argb[y * w + x];
            Tex.pixel(img, x, y, c == 0 ? 0x00000000 : c);
        }
        id = MC.id("thumb/" + (counter++));
        Tex.register(id, "nightmatica thumb", img, w > 64 || h > 64);
        CACHE.put(key, id);
        if (CACHE.size() > 32) {
            var it = CACHE.entrySet().iterator();
            var old = it.next();
            it.remove();
            Tex.release(old.getValue());
        }
        return id;
    }
}
