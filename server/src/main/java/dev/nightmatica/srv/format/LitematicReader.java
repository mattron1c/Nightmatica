package dev.nightmatica.srv.format;

import com.sk89q.worldedit.extent.clipboard.BlockArrayClipboard;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardReader;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.CuboidRegion;
import com.sk89q.worldedit.util.concurrency.LazyReference;
import com.sk89q.worldedit.world.block.BlockState;
import org.enginehub.linbus.tree.LinCompoundTag;
import org.enginehub.linbus.tree.LinTag;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * Reads Litematica's .litematic (clean-room, from the documented NBT layout - no Litematica code).
 * All regions are merged into one clipboard whose minimum corner is (0,0,0), so `//paste` puts the
 * schematic's corner at your feet just like a Litematica placement at your position.
 */
public final class LitematicReader implements ClipboardReader {
    private final InputStream in;

    public LitematicReader(InputStream in) { this.in = in; }

    @Override
    public void close() throws IOException { in.close(); }

    static int bitsFor(int paletteSize) {
        return Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, paletteSize - 1)));
    }

    private record Region(LinCompoundTag tag, int minX, int minY, int minZ, int sx, int sy, int sz, int px, int py, int pz) {}

    @Override
    public Clipboard read(UUID uuid, Function<BlockVector3, Clipboard> provider) throws IOException {
        // lenient: Litematica's own saves of huge areas are often cut off mid-file; keep what arrived
        LenientNbt.Result lr = LenientNbt.readGzip(in);
        LinCompoundTag root = lr.root();
        if (lr.truncatedAt() != null)
            Env.log.warning("This .litematic is incomplete (Litematica stopped writing it at " + lr.truncatedAt()
                    + "). Loading everything before that point; the rest is air, entities/block entities are missing.");
        int dv = Nbt.getInt(root, "MinecraftDataVersion", 0);
        LinCompoundTag regionsTag = Nbt.getCompound(root, "Regions");
        List<Region> regions = new ArrayList<>();
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (Map.Entry<String, LinTag<?>> e : regionsTag.value().entrySet()) {
            if (!(e.getValue() instanceof LinCompoundTag r)) continue;
            LinCompoundTag p = Nbt.getCompound(r, "Position"), s = Nbt.getCompound(r, "Size");
            if (!Nbt.has(r, "Size") && regionsTag.value().size() == 1)
                s = Nbt.getCompound(Nbt.getCompound(root, "Metadata"), "EnclosingSize"); // lost in a cut-off file
            int px = Nbt.getInt(p, "x", 0), py = Nbt.getInt(p, "y", 0), pz = Nbt.getInt(p, "z", 0);
            int sx = Nbt.getInt(s, "x", 0), sy = Nbt.getInt(s, "y", 0), sz = Nbt.getInt(s, "z", 0);
            if (sx == 0 || sy == 0 || sz == 0) continue;
            int rx = px + (sx < 0 ? sx + 1 : 0), ry = py + (sy < 0 ? sy + 1 : 0), rz = pz + (sz < 0 ? sz + 1 : 0);
            Region reg = new Region(r, rx, ry, rz, Math.abs(sx), Math.abs(sy), Math.abs(sz), px, py, pz);
            regions.add(reg);
            minX = Math.min(minX, rx); minY = Math.min(minY, ry); minZ = Math.min(minZ, rz);
            maxX = Math.max(maxX, rx + reg.sx); maxY = Math.max(maxY, ry + reg.sy); maxZ = Math.max(maxZ, rz + reg.sz);
        }
        if (regions.isEmpty()) throw new IOException("Litematic has no regions");

        BlockVector3 min = BlockVector3.at(0, 0, 0);
        BlockArrayClipboard cb = new BlockArrayClipboard(new CuboidRegion(min,
                BlockVector3.at(maxX - minX - 1, maxY - minY - 1, maxZ - minZ - 1)), uuid == null ? UUID.randomUUID() : uuid);
        cb.setOrigin(min);
        int[] unknown = {0};

        for (Region r : regions) {
            List<LinCompoundTag> palTag = Nbt.getCompounds(r.tag, "BlockStatePalette");
            BlockState[] remap = new BlockState[Math.max(1, palTag.size())];
            for (int i = 0; i < palTag.size(); i++) {
                remap[i] = Convert.state(Nbt.stateString(palTag.get(i)), dv, unknown);
            }
            if (palTag.isEmpty()) { remap[0] = Convert.state("minecraft:air", 0, null); }
            long[] arr = Nbt.getLongArray(r.tag, "BlockStates");
            if (arr == null) arr = new long[0];
            int bits = bitsFor(palTag.size());
            long mask = (1L << bits) - 1;
            int ox = r.minX - minX, oy = r.minY - minY, oz = r.minZ - minZ;
            long idx = 0;
            for (int y = 0; y < r.sy; y++) {
                for (int z = 0; z < r.sz; z++) {
                    for (int x = 0; x < r.sx; x++, idx++) {
                        long start = idx * bits;
                        int si = (int) (start >> 6);
                        int ei = (int) (((idx + 1) * bits - 1) >> 6);
                        int off = (int) (start & 63);
                        if (ei >= arr.length) continue;
                        int v = si == ei ? (int) ((arr[si] >>> off) & mask)
                                : (int) (((arr[si] >>> off) | (arr[ei] << (64 - off))) & mask);
                        if (v >= remap.length) continue;
                        // sub-regions may overlap: air never wipes what another one placed there
                        if (regions.size() > 1 && remap[v].getMaterial().isAir() && cb.getBlock(x + ox, y + oy, z + oz).getOrdinal() != 0) continue;
                        cb.setBlock(x + ox, y + oy, z + oz, remap[v]);
                    }
                }
            }
            for (LinCompoundTag be : Nbt.getCompounds(r.tag, "TileEntities")) {
                int x = Nbt.getInt(be, "x", -1), y = Nbt.getInt(be, "y", -1), z = Nbt.getInt(be, "z", -1);
                if (x < 0 || y < 0 || z < 0 || x >= r.sx || y >= r.sy || z >= r.sz) continue;
                LinCompoundTag data = Convert.fixBlockEntity(Convert.without(be, "x", "y", "z"), dv);
                BlockVector3 at = BlockVector3.at(x + ox, y + oy, z + oz);
                try {
                    cb.setBlock(at, cb.getBlock(at).toBaseBlock(LazyReference.computed(data)));
                } catch (Exception ignored) {}
            }
            // entity positions are relative to the region's Position corner
            int ex = r.px - minX, ey = r.py - minY, ez = r.pz - minZ;
            for (LinCompoundTag en : Nbt.getCompounds(r.tag, "Entities")) {
                LinCompoundTag shifted = shift(en, ex, ey, ez);
                Convert.addEntity(cb, shifted, min, dv);
            }
        }
        if (unknown[0] > 0) Env.log.warning(unknown[0] + " unknown block state(s) in .litematic were replaced by air");
        return cb;
    }

    /** Pos (and block_pos) + offset, so they become relative to the clipboard minimum. */
    static LinCompoundTag shift(LinCompoundTag t, int dx, int dy, int dz) {
        LinCompoundTag.Builder b = t.toBuilder();
        double[] pos = Nbt.getDoubles(t, "Pos");
        if (pos.length == 3) b.put("Pos", Nbt.doubles(pos[0] + dx, pos[1] + dy, pos[2] + dz));
        int[] bp = Nbt.getIntArray(t, "block_pos");
        if (bp != null && bp.length == 3) b.putIntArray("block_pos", new int[]{bp[0] + dx, bp[1] + dy, bp[2] + dz});
        else if (Nbt.has(t, "TileX")) {
            b.putIntArray("block_pos", new int[]{Nbt.getInt(t, "TileX", 0) + dx, Nbt.getInt(t, "TileY", 0) + dy, Nbt.getInt(t, "TileZ", 0) + dz});
            b.remove("TileX").remove("TileY").remove("TileZ");
        }
        return b.build();
    }
}
