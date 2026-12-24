package dev.nightmatica.io;

import dev.nightmatica.compat.MC;
import dev.nightmatica.compat.Nbts;
import com.mojang.serialization.Dynamic;
import net.minecraft.SharedConstants;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.util.datafix.fixes.References;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Block-state strings &lt;-&gt; BlockState, with Mojang's DataFixer for files written by older game versions
 * (so a 1.20 schematic with "minecraft:grass" loads as short_grass instead of air).
 */
public final class StateCodec {
    private StateCodec() {}

    private static final ConcurrentHashMap<String, String> STRING_CACHE = new ConcurrentHashMap<>();
    public static volatile int unknownStates;

    public static int currentDataVersion() {
        return MC.dataVersion();
    }

    public static String serialize(BlockState state) {
        return BlockStateParser.serialize(state);
    }

    /** Parses "minecraft:oak_stairs[facing=east]". Unknown blocks become air (and are counted). */
    public static BlockState parse(String s, int dataVersion) {
        String fixed = s;
        int cur = currentDataVersion();
        if (dataVersion > 0 && dataVersion < cur) {
            String key = dataVersion + "|" + s;
            fixed = STRING_CACHE.computeIfAbsent(key, k -> fixFlat(s, dataVersion, cur));
        }
        try {
            return BlockStateParser.parseForBlock(MC.blocks(), fixed, false).blockState();
        } catch (Exception e) {
            // Unknown properties: retry with the bare block id.
            try {
                int br = fixed.indexOf('[');
                if (br > 0) return BlockStateParser.parseForBlock(MC.blocks(), fixed.substring(0, br), false).blockState();
            } catch (Exception ignored) {}
            unknownStates++;
            return Blocks.AIR.defaultBlockState();
        }
    }

    private static String fixFlat(String s, int from, int to) {
        try {
            Tag t = DataFixers.getDataFixer().update(References.FLAT_BLOCK_STATE, new Dynamic<>(NbtOps.INSTANCE, StringTag.valueOf(s)), from, to).getValue();
            return Nbts.asString(t, s);
        } catch (Exception e) {
            return s;
        }
    }

    /**
     * A saved block state: {Name, Properties}, the {id, properties} spelling of Minecraft 26.3, or just the
     * block's name, which is how 26.3 stores default states (inside mixed lists wrapped as {"": name}).
     */
    public static BlockState fromTag(Tag tag, int dataVersion) {
        Tag t = tag;
        int cur = currentDataVersion();
        if (dataVersion > 0 && dataVersion < cur) {
            try {
                t = DataFixers.getDataFixer().update(References.BLOCK_STATE, new Dynamic<>(NbtOps.INSTANCE, tag), dataVersion, cur).getValue();
            } catch (Exception ignored) {}
        }
        CompoundTag c = new CompoundTag();
        String name = nameOf(t);
        c.putString(NAME, name);
        if (t instanceof CompoundTag ct) {
            CompoundTag props = Nbts.getCompoundOrEmpty(ct, ct.contains("properties") ? "properties" : "Properties");
            if (!props.isEmpty()) c.put(PROPERTIES, props);
        }
        BlockState st = NbtUtils.readBlockState(MC.blocks(), c);
        if (st.isAir() && !name.endsWith("air")) unknownStates++;
        return st;
    }

    /** Block name of a saved block state in any of its spellings. */
    public static String nameOf(Tag t) {
        if (!(t instanceof CompoundTag c)) return Nbts.asString(t, "");
        for (String k : new String[]{"Name", "id", ""}) if (c.contains(k)) return Nbts.getStringOr(c, k, "");
        return "";
    }

    //#if MC >= 260300
    private static final String NAME = "id", PROPERTIES = "properties";
    //#else
    private static final String NAME = "Name", PROPERTIES = "Properties";
    //#endif

    /** Always the classic {Name, Properties}, so every other tool and Minecraft version can read the file. */
    public static CompoundTag toCompound(BlockState state) {
        CompoundTag t = NbtUtils.writeBlockState(state);
        //#if MC >= 260300
        CompoundTag c = new CompoundTag();
        c.putString("Name", Nbts.getStringOr(t, NAME, "minecraft:air"));
        if (t.contains(PROPERTIES)) c.put("Properties", Nbts.getCompoundOrEmpty(t, PROPERTIES));
        t = c;
        //#endif
        return t;
    }

    public static CompoundTag fixBlockEntity(CompoundTag tag, int dataVersion) {
        return fix(References.BLOCK_ENTITY, tag, dataVersion);
    }

    public static CompoundTag fixEntity(CompoundTag tag, int dataVersion) {
        return fix(References.ENTITY, tag, dataVersion);
    }

    private static CompoundTag fix(com.mojang.datafixers.DSL.TypeReference type, CompoundTag tag, int dataVersion) {
        int cur = currentDataVersion();
        if (dataVersion <= 0 || dataVersion >= cur) return tag;
        try {
            Tag fixed = DataFixers.getDataFixer().update(type, new Dynamic<>(NbtOps.INSTANCE, (Tag) tag), dataVersion, cur).getValue();
            return fixed instanceof CompoundTag c ? c : tag;
        } catch (Exception e) {
            return tag;
        }
    }
}
