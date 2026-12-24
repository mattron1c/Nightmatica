package dev.nightmatica.paste;

/**
 * Greedy 3D box merging. Turns a cube of block ids into as few axis-aligned boxes of one id as it
 * can, which is what lets one /fill or //set replace thousands of single /setblock commands.
 */
public final class Greedy {
    private Greedy() {}

    @FunctionalInterface
    public interface BoxSink { void box(int id, int x0, int y0, int z0, int x1, int y1, int z1); }

    /**
     * @param cell ids indexed (y * n + z) * n + x; -1 = nothing to place. Consumed (set to -1).
     * @param n edge length of the cube
     * @param maxVolume largest box allowed (vanilla /fill: 32768)
     */
    public static void merge(int[] cell, int n, long maxVolume, BoxSink sink) {
        int nn = n * n;
        for (int y = 0; y < n; y++) {
            for (int z = 0; z < n; z++) {
                for (int x = 0; x < n; x++) {
                    int i = y * nn + z * n + x;
                    int id = cell[i];
                    if (id < 0) continue;
                    // grow along x
                    int x1 = x;
                    while (x1 + 1 < n && cell[i + (x1 + 1 - x)] == id && (long) (x1 + 2 - x) <= maxVolume) x1++;
                    int w = x1 - x + 1;
                    // grow along z
                    int z1 = z;
                    outerZ:
                    while (z1 + 1 < n && (long) w * (z1 + 2 - z) <= maxVolume) {
                        int base = y * nn + (z1 + 1) * n;
                        for (int xx = x; xx <= x1; xx++) if (cell[base + xx] != id) break outerZ;
                        z1++;
                    }
                    int d = z1 - z + 1;
                    // grow along y
                    int y1 = y;
                    outerY:
                    while (y1 + 1 < n && (long) w * d * (y1 + 2 - y) <= maxVolume) {
                        int base = (y1 + 1) * nn;
                        for (int zz = z; zz <= z1; zz++) {
                            int row = base + zz * n;
                            for (int xx = x; xx <= x1; xx++) if (cell[row + xx] != id) break outerY;
                        }
                        y1++;
                    }
                    for (int yy = y; yy <= y1; yy++)
                        for (int zz = z; zz <= z1; zz++) {
                            int row = yy * nn + zz * n;
                            for (int xx = x; xx <= x1; xx++) cell[row + xx] = -1;
                        }
                    sink.box(id, x, y, z, x1, y1, z1);
                }
            }
        }
    }
}
