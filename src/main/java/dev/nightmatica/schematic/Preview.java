package dev.nightmatica.schematic;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;

/** Top-down map-style thumbnail (like a filled map) for the library. */
public final class Preview {
    private Preview() {}

    public static void compute(Clip clip, int maxSide) {
        int w, h;
        if (clip.sizeX >= clip.sizeZ) { w = Math.min(maxSide, clip.sizeX); h = Math.max(1, (int) Math.round(w * clip.sizeZ / (double) clip.sizeX)); }
        else { h = Math.min(maxSide, clip.sizeZ); w = Math.max(1, (int) Math.round(h * clip.sizeX / (double) clip.sizeZ)); }
        int n = clip.palette.size();
        int[] color = new int[n];
        boolean[] see = new boolean[n];
        for (int i = 0; i < n; i++) {
            BlockState s = clip.palette.get(i);
            int c = 0;
            try {
                MapColor mc = s.getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                c = mc == null ? 0 : mc.col;
            } catch (Throwable ignored) {}
            color[i] = c;
            see[i] = s.isAir() || c == 0;
        }
        int[] px = new int[w * h];
        int[] heights = new int[w * h];
        for (int pz = 0; pz < h; pz++) {
            int z = Math.min(clip.sizeZ - 1, (int) ((pz + 0.5) * clip.sizeZ / h));
            for (int pxx = 0; pxx < w; pxx++) {
                int x = Math.min(clip.sizeX - 1, (int) ((pxx + 0.5) * clip.sizeX / w));
                int found = -1, y;
                for (y = clip.sizeY - 1; y >= 0; y--) {
                    int id = clip.get(x, y, z);
                    if (!see[id]) { found = id; break; }
                }
                heights[pz * w + pxx] = y;
                px[pz * w + pxx] = found < 0 ? 0 : 0xFF000000 | color[found];
            }
        }
        // Simple north-light shading like vanilla maps.
        for (int pz = 0; pz < h; pz++) {
            for (int pxx = 0; pxx < w; pxx++) {
                int i = pz * w + pxx;
                if (px[i] == 0) continue;
                int north = pz > 0 ? heights[i - w] : heights[i];
                float f = heights[i] > north ? 1.08f : heights[i] < north ? 0.82f : 0.95f;
                int c = px[i];
                int r = Math.min(255, (int) (((c >> 16) & 255) * f)), g = Math.min(255, (int) (((c >> 8) & 255) * f)), b = Math.min(255, (int) ((c & 255) * f));
                px[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        clip.meta.preview = px;
        clip.meta.previewW = w;
        clip.meta.previewH = h;
    }
}
