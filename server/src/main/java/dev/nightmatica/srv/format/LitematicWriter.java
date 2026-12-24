package dev.nightmatica.srv.format;

import com.sk89q.worldedit.entity.BaseEntity;
import com.sk89q.worldedit.entity.Entity;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardWriter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.util.Location;
import com.sk89q.worldedit.world.block.BaseBlock;
import org.enginehub.linbus.tree.*;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** Writes a FAWE clipboard as a single-region .litematic (version 7), e.g. `//schem save name litematic`. */
public final class LitematicWriter implements ClipboardWriter {
    private final OutputStream out;

    public LitematicWriter(OutputStream out) { this.out = out; }

    @Override
    public void close() throws IOException { out.close(); }

    @Override
    public void write(Clipboard cb) throws IOException {
        BlockVector3 min = cb.getRegion().getMinimumPoint();
        BlockVector3 dim = cb.getDimensions();
        int sx = dim.x(), sy = dim.y(), sz = dim.z();
        long volume = (long) sx * sy * sz;
        LinkedHashMap<String, Integer> palette = new LinkedHashMap<>();
        palette.put("minecraft:air", 0);
        int[] ids = new int[(int) Math.min(Integer.MAX_VALUE - 8, volume)];
        if (volume > ids.length) throw new IOException("Area too large for a .litematic file - save as nightmatic instead");
        List<LinCompoundTag> tiles = new ArrayList<>();
        long nonAir = 0;
        int i = 0;
        for (int y = 0; y < sy; y++)
            for (int z = 0; z < sz; z++)
                for (int x = 0; x < sx; x++, i++) {
                    BaseBlock b = cb.getFullBlock(min.add(x, y, z));
                    if (b.getBlockType().getMaterial().isAir()) continue;
                    nonAir++;
                    String key = b.toImmutableState().getAsString();
                    Integer id = palette.get(key);
                    if (id == null) { id = palette.size(); palette.put(key, id); }
                    ids[i] = id;
                    var ref = b.getNbtReference();
                    LinCompoundTag nbt = ref == null ? null : ref.getValue();
                    if (nbt != null) tiles.add(nbt.toBuilder().putInt("x", x).putInt("y", y).putInt("z", z).build());
                }
        int bits = LitematicReader.bitsFor(palette.size());
        long[] packed = new long[(int) ((volume * bits + 63) / 64)];
        for (int k = 0; k < ids.length && k < volume; k++) {
            long v = ids[k];
            long start = (long) k * bits;
            int si = (int) (start >> 6), off = (int) (start & 63);
            packed[si] |= v << off;
            if (off + bits > 64) packed[si + 1] |= v >>> (64 - off);
        }
        List<LinCompoundTag> pal = new ArrayList<>();
        for (String s : palette.keySet()) pal.add(Nbt.stateCompound(s));

        List<LinCompoundTag> entities = new ArrayList<>();
        for (Entity e : cb.getEntities()) {
            BaseEntity st = e.getState();
            if (st == null) continue;
            Location l = e.getLocation();
            LinCompoundTag nbt = st.getNbtReference() == null ? null : st.getNbtReference().getValue();
            LinCompoundTag.Builder b = nbt == null ? LinCompoundTag.builder() : nbt.toBuilder();
            b.remove("UUID");
            b.putString("id", st.getType().id());
            b.put("Pos", Nbt.doubles(l.x() - min.x(), l.y() - min.y(), l.z() - min.z()));
            int[] bp = nbt == null ? null : Nbt.getIntArray(nbt, "block_pos");
            if (bp != null && bp.length == 3) b.putIntArray("block_pos", new int[]{bp[0] - min.x(), bp[1] - min.y(), bp[2] - min.z()});
            entities.add(b.build());
        }

        LinCompoundTag size = LinCompoundTag.builder().putInt("x", sx).putInt("y", sy).putInt("z", sz).build();
        long now = System.currentTimeMillis();
        LinCompoundTag region = LinCompoundTag.builder()
                .put("Position", LinCompoundTag.builder().putInt("x", 0).putInt("y", 0).putInt("z", 0).build())
                .put("Size", size)
                .put("BlockStatePalette", Nbt.compounds(pal))
                .putLongArray("BlockStates", packed)
                .put("TileEntities", Nbt.compounds(tiles))
                .put("Entities", Nbt.compounds(entities))
                .put("PendingBlockTicks", Nbt.compounds(List.of()))
                .put("PendingFluidTicks", Nbt.compounds(List.of()))
                .build();
        LinCompoundTag meta = LinCompoundTag.builder()
                .putString("Name", "NightmaticaSRV export").putString("Author", "NightmaticaSRV").putString("Description", "")
                .putInt("RegionCount", 1)
                .putInt("TotalBlocks", (int) Math.min(Integer.MAX_VALUE, nonAir))
                .putInt("TotalVolume", (int) Math.min(Integer.MAX_VALUE, volume))
                .putLong("TimeCreated", now).putLong("TimeModified", now)
                .put("EnclosingSize", size)
                .build();
        LinCompoundTag root = LinCompoundTag.builder()
                .putInt("MinecraftDataVersion", Convert.dataVersion())
                .putInt("Version", 7).putInt("SubVersion", 1)
                .put("Metadata", meta)
                .put("Regions", LinCompoundTag.builder().put("Main", region).build())
                .build();
        out.write(Nbt.writeGzip(root));
        out.flush();
    }
}
