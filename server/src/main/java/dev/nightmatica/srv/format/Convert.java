package dev.nightmatica.srv.format;

import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.entity.BaseEntity;
import com.sk89q.worldedit.extension.platform.Capability;
import com.sk89q.worldedit.extension.platform.Platform;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.util.Location;
import com.sk89q.worldedit.util.concurrency.LazyReference;
import com.sk89q.worldedit.world.DataFixer;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockTypes;
import com.sk89q.worldedit.world.entity.EntityType;
import com.sk89q.worldedit.world.entity.EntityTypes;
import org.enginehub.linbus.tree.LinCompoundTag;
import org.enginehub.linbus.tree.LinIntArrayTag;
import org.enginehub.linbus.tree.LinTag;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** Version fixing (FAWE's own DataFixer) and conversion of raw NBT into WorldEdit objects. */
public final class Convert {
    private Convert() {}

    private static final ConcurrentHashMap<String, BlockState> STATE_CACHE = new ConcurrentHashMap<>();

    public static Platform platform() {
        return WorldEdit.getInstance().getPlatformManager().queryCapability(Capability.WORLD_EDITING);
    }

    public static int dataVersion() {
        try {
            return platform().getDataVersion();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static DataFixer fixer(int fileVersion) {
        if (fileVersion <= 0) return null;
        try {
            Platform p = platform();
            return fileVersion < p.getDataVersion() ? p.getDataFixer() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Parses a state string, upgrading it from an older data version first; unknown blocks become air. */
    public static BlockState state(String s, int fileVersion, int[] unknown) {
        DataFixer f = fixer(fileVersion);
        String key = f == null ? s : fileVersion + "|" + s;
        BlockState cached = STATE_CACHE.get(key);
        if (cached != null) return cached;
        String fixed = s;
        if (f != null) {
            try {
                fixed = f.fixUp(DataFixer.FixTypes.BLOCK_STATE, s, fileVersion);
            } catch (Throwable ignored) {}
        }
        BlockState st;
        try {
            st = BlockState.get(fixed);
        } catch (Throwable t) {
            st = null;
        }
        if (st == null) {
            if (unknown != null) unknown[0]++;
            st = BlockTypes.AIR.getDefaultState();
        } else if (STATE_CACHE.size() < 200_000) {
            STATE_CACHE.put(key, st);
        }
        return st;
    }

    public static LinCompoundTag fixBlockEntity(LinCompoundTag t, int fileVersion) {
        DataFixer f = fixer(fileVersion);
        if (f == null) return t;
        try {
            return f.fixUp(DataFixer.FixTypes.BLOCK_ENTITY, t, fileVersion);
        } catch (Throwable e) {
            return t;
        }
    }

    public static LinCompoundTag fixEntity(LinCompoundTag t, int fileVersion) {
        DataFixer f = fixer(fileVersion);
        if (f == null) return t;
        try {
            return f.fixUp(DataFixer.FixTypes.ENTITY, t, fileVersion);
        } catch (Throwable e) {
            return t;
        }
    }

    /**
     * Adds an entity whose Pos / block_pos are relative to the clipboard's minimum corner. The stored NBT
     * is what WorldEdit expects: id, no Pos, no UUID (FAWE gives the spawned copy a fresh one) and a
     * world-space block_pos for item frames / paintings so the paste transform moves them correctly.
     * @return true if the entity was added
     */
    public static boolean addEntity(Clipboard cb, LinCompoundTag nbt, BlockVector3 min, int fileVersion) {
        nbt = fixEntity(nbt, fileVersion);
        String id = Nbt.getString(nbt, "id", "");
        if (id.isEmpty()) return false;
        EntityType type = EntityTypes.get(id.contains(":") ? id : "minecraft:" + id);
        if (type == null) return false;
        double[] pos = Nbt.getDoubles(nbt, "Pos");
        if (pos.length < 3) return false;
        {
            // keep entities inside the box: a negative position would break the file on //schem save -> load
            BlockVector3 d = cb.getDimensions();
            int[] s = {d.x(), d.y(), d.z()};
            for (int i = 0; i < 3; i++) {
                if (Double.isNaN(pos[i]) || pos[i] < -2 || pos[i] > s[i] + 2) return false;
                pos[i] = Math.max(0, Math.min(s[i], pos[i]));
            }
        }
        double[] rot = Nbt.getDoubles(nbt, "Rotation");
        float yaw = rot.length > 0 ? (float) rot[0] : 0f, pitch = rot.length > 1 ? (float) rot[1] : 0f;
        int[] bp = Nbt.getIntArray(nbt, "block_pos");
        if (bp != null && bp.length == 3) {
            BlockVector3 d = cb.getDimensions();
            boolean inside = bp[0] >= -2 && bp[1] >= -2 && bp[2] >= -2 && bp[0] <= d.x() + 2 && bp[1] <= d.y() + 2 && bp[2] <= d.z() + 2;
            // a block_pos that clearly is not relative to this schematic: rebuild it from Pos
            if (!inside) nbt = nbt.toBuilder().put("block_pos", LinIntArrayTag.of(
                    (int) Math.floor(pos[0]), (int) Math.floor(pos[1]), (int) Math.floor(pos[2]))).build();
        }
        LinCompoundTag data = clean(nbt, min, true);
        Location loc = new Location(cb, min.x() + pos[0], min.y() + pos[1], min.z() + pos[2], yaw, pitch);
        return cb.createEntity(loc, new BaseEntity(type, LazyReference.computed(data))) != null;
    }

    private static LinCompoundTag clean(LinCompoundTag nbt, BlockVector3 min, boolean top) {
        LinCompoundTag.Builder b = nbt.toBuilder();
        b.remove("UUID").remove("UUIDMost").remove("UUIDLeast");
        if (top) b.remove("Pos");
        int[] bp = Nbt.getIntArray(nbt, "block_pos");
        if (bp == null && Nbt.has(nbt, "TileX")) {
            bp = new int[]{Nbt.getInt(nbt, "TileX", 0), Nbt.getInt(nbt, "TileY", 0), Nbt.getInt(nbt, "TileZ", 0)};
            b.remove("TileX").remove("TileY").remove("TileZ");
        }
        if (bp != null && bp.length == 3)
            b.put("block_pos", LinIntArrayTag.of(bp[0] + min.x(), bp[1] + min.y(), bp[2] + min.z()));
        List<LinCompoundTag> passengers = Nbt.getCompounds(nbt, "Passengers");
        if (!passengers.isEmpty()) {
            List<LinCompoundTag> np = new ArrayList<>(passengers.size());
            for (LinCompoundTag p : passengers) np.add(clean(p, min, false));
            b.put("Passengers", Nbt.compounds(np));
        }
        return b.build();
    }

    /** Copy of the tag without the given keys. */
    public static LinCompoundTag without(LinCompoundTag t, String... keys) {
        LinCompoundTag.Builder b = t.toBuilder();
        for (String k : keys) b.remove(k);
        return b.build();
    }

    public static LinTag<?> tag(LinCompoundTag t, String k) { return Nbt.get(t, k); }
}
