package dev.nightmatica.capture;

import dev.nightmatica.compat.MC;
import dev.nightmatica.compat.Nbts;
import dev.nightmatica.io.StateCodec;
import dev.nightmatica.schematic.Clip;
import dev.nightmatica.schematic.Section;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Copies saved chunks from the world folder into a clip without loading them into the game. Minecraft
 * stores a section as a palette plus packed indices, exactly like {@link Section}, so most sections only
 * need their palette translated. Safe to call from many threads.
 */
final class DiskGrab {
    private static final int FIRST_VERSION = 2860;

    private final Clip clip;
    private final BlockPos min, max;
    private final boolean blockEntities;
    private final int entityMode;
    private final int dataVersion = MC.dataVersion();
    /** Raw palette-entry bytes to clip palette id. */
    private final ConcurrentHashMap<Key, Integer> ids = new ConcurrentHashMap<>();

    DiskGrab(Clip clip, BlockPos min, BlockPos max, boolean blockEntities, int entityMode) {
        this.clip = clip;
        this.min = min;
        this.max = max;
        this.blockEntities = blockEntities;
        this.entityMode = entityMode;
    }

    private static final class Key {
        private final byte[] a;
        private final int from, len, version, hash;
        Key(byte[] a, int from, int len, int version) {
            this.a = a; this.from = from; this.len = len; this.version = version;
            int h = version;
            for (int i = 0; i < len; i++) h = h * 31 + a[from + i];
            hash = h;
        }
        Key own() { return new Key(Arrays.copyOfRange(a, from, from + len), 0, len, version); }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object o) {
            return o instanceof Key k && k.hash == hash && k.version == version && Arrays.equals(a, from, from + len, k.a, k.from, k.from + k.len);
        }
    }

    private record Pending(int index, Section section) {}

    /**
     * Copies one chunk's blocks and block entities.
     * @return false when it has to be loaded by the game instead (never generated, unfinished, or last
     *         saved by a version before 1.18)
     */
    boolean chunk(RegionReader region, int cx, int cz) throws IOException {
        RegionReader.Buffers b = RegionReader.BUFFERS.get();
        int len = region.read(cx, cz, b);
        if (len < 0) return false;
        ChunkNbt n = new ChunkNbt(b.out, len);
        n.root();
        boolean full = false;
        int version = 0;
        List<Pending> out = new ArrayList<>();
        List<CompoundTag> bes = new ArrayList<>();
        int t, sectionsAt = -1;
        while ((t = n.next()) != 0) {
            if (t == ChunkNbt.INT && n.is("DataVersion")) {
                version = n.i4();
            } else if (t == ChunkNbt.STRING && n.is("Status")) {
                String s = n.string();
                if (!s.equals("minecraft:full") && !s.equals("full")) return false;
                full = true;
            } else if (t == ChunkNbt.LIST && n.is("sections")) {
                sectionsAt = n.p;
                n.skip(t);
            } else if (blockEntities && t == ChunkNbt.LIST && n.is("block_entities")) {
                n.compounds(bes::add);
            } else {
                n.skip(t);
            }
        }
        // 1.18 introduced the layout read here; anything older has to be converted by the game
        if (!full || sectionsAt < 0 || version < FIRST_VERSION || version > dataVersion) return false;
        n.p = sectionsAt;
        int type = n.u1(), count = n.i4();
        for (int i = 0; i < count; i++) {
            if (type != ChunkNbt.COMPOUND) n.skip(type);
            else section(n, cx, cz, version, out);
        }
        for (Pending s : out) clip.sections[s.index] = s.section;
        for (CompoundTag raw : bes) {
            CompoundTag be = version == dataVersion ? raw : StateCodec.fixBlockEntity(raw, version);
            int x = Nbts.getIntOr(be, "x", Integer.MIN_VALUE), y = Nbts.getIntOr(be, "y", 0), z = Nbts.getIntOr(be, "z", 0);
            if (x < min.getX() || y < min.getY() || z < min.getZ() || x > max.getX() || y > max.getY() || z > max.getZ()) continue;
            be.remove("x"); be.remove("y"); be.remove("z"); be.remove("keepPacked");
            synchronized (clip.blockEntities) {
                clip.blockEntities.put(Clip.key(x - min.getX(), y - min.getY(), z - min.getZ()), be);
            }
        }
        return true;
    }

    private static final int[] NONE = new int[0];

    private void section(ChunkNbt n, int cx, int cz, int version, List<Pending> out) throws IOException {
        int sy = Integer.MIN_VALUE;
        int[] pal = NONE;
        long[] data = null;
        int statesAt = -1;
        int t;
        while ((t = n.next()) != 0) {
            if (t == ChunkNbt.BYTE && n.is("Y")) sy = (byte) n.u1();
            else if (t == ChunkNbt.COMPOUND && n.is("block_states")) { statesAt = n.p; n.skip(t); }
            else n.skip(t);
        }
        if (sy == Integer.MIN_VALUE || statesAt < 0) return;
        int index = SectionGrab.clipIndex(clip, min, cx, sy, cz);
        if (index < 0) return;
        int after = n.p;
        n.p = statesAt;
        while ((t = n.next()) != 0) {
            if (t == ChunkNbt.LIST && n.is("palette")) {
                int type = n.u1(), count = n.i4();
                if (count < 0 || count > Section.VOLUME) throw new IOException("Bad palette size " + count);
                pal = new int[count];
                for (int i = 0; i < count; i++) {
                    int from = n.p;
                    n.skip(type);
                    pal[i] = id(n, type, from, n.p, version);
                }
            } else if (t == ChunkNbt.LONGS && n.is("data")) data = n.longs();
            else n.skip(t);
        }
        n.p = after;
        if (pal.length == 0) return;
        Section s = SectionGrab.fromVanilla(pal, data, cx << 4, sy << 4, cz << 4, min, max);
        if (s != null) out.add(new Pending(index, s));
    }

    private int id(ChunkNbt n, int type, int from, int to, int version) throws IOException {
        Key k = new Key(n.a, from, to - from, version);
        Integer id = ids.get(k);
        if (id != null) return id;
        // 26.3 writes default states as plain names
        Tag tag = type == ChunkNbt.STRING ? StringTag.valueOf(new String(n.a, from + 2, to - from - 2, java.nio.charset.StandardCharsets.UTF_8)) : n.compound(from, to);
        BlockState st = StateCodec.fromTag(tag, version);
        if (st.isAir() && !StateCodec.nameOf(tag).endsWith("air")) throw new IOException("Unknown block " + tag);
        id = st.isAir() && st == net.minecraft.world.level.block.Blocks.AIR.defaultBlockState() ? 0 : clip.palette.idOf(st);
        ids.put(k.own(), id);
        return id;
    }

    // ------------------------------------------------------------------ entities

    private static final Set<String> NOT_DECORATION = Set.of("item", "experience_orb", "arrow", "spectral_arrow", "trident", "snowball", "egg",
            "ender_pearl", "experience_bottle", "potion", "splash_potion", "lingering_potion", "fireball", "small_fireball", "dragon_fireball",
            "wither_skull", "wind_charge", "breeze_wind_charge", "shulker_bullet", "llama_spit", "fishing_bobber", "firework_rocket", "player");

    private final ConcurrentHashMap<String, Boolean> wanted = new ConcurrentHashMap<>();

    /** Same choice as {@link EntityGrab#wanted}, from the saved id alone. */
    @SuppressWarnings("unchecked")
    private boolean wanted(String id) {
        if (id.isEmpty() || id.equals("minecraft:player")) return false;
        if (entityMode >= 2) return true;
        return wanted.computeIfAbsent(id, k -> {
            String path = k.startsWith("minecraft:") ? k.substring(10) : k;
            if (NOT_DECORATION.contains(path)) return false;
            if (path.equals("armor_stand") || path.equals("mannequin")) return true;
            for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE)
                if (BuiltInRegistries.ENTITY_TYPE.getKey(type).toString().equals(k))
                    return !DefaultAttributes.hasSupplier((EntityType<? extends LivingEntity>) type);
            return true;
        });
    }

    /** Copies the entities saved for one chunk (a region file of their own). */
    void entities(RegionReader region, int cx, int cz) throws IOException {
        RegionReader.Buffers b = RegionReader.BUFFERS.get();
        int len = region.read(cx, cz, b);
        if (len < 0) return;
        ChunkNbt n = new ChunkNbt(b.out, len);
        n.root();
        List<CompoundTag> list = new ArrayList<>();
        int version = 0, t;
        while ((t = n.next()) != 0) {
            if (t == ChunkNbt.INT && n.is("DataVersion")) version = n.i4();
            else if (t == ChunkNbt.LIST && n.is("Entities")) n.compounds(list::add);
            else n.skip(t);
        }
        for (CompoundTag raw : list) {
            CompoundTag e = StateCodec.fixEntity(raw, version);
            if (!wanted(Nbts.getStringOr(e, "id", ""))) continue;
            ListTag pos = Nbts.getListOrEmpty(e, "Pos");
            double x = Nbts.getDoubleOr(pos, 0, Double.NaN), y = Nbts.getDoubleOr(pos, 1, 0), z = Nbts.getDoubleOr(pos, 2, 0);
            if (!(x >= min.getX() && y >= min.getY() && z >= min.getZ() && x < max.getX() + 1 && y < max.getY() + 1 && z < max.getZ() + 1)) continue;
            EntityGrab.relativize(e, min);
            synchronized (clip.entities) { clip.entities.add(e); }
        }
    }
}
