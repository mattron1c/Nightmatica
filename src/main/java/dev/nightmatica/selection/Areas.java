package dev.nightmatica.selection;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.nightmatica.Nightmatica;
import dev.nightmatica.compat.MC;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Named selections that can be picked again later, kept per world or server in nightmatica/areas.json. */
public final class Areas {
    private Areas() {}

    public static final class Area {
        public String name = "", world = "", dimension = "";
        public int x1, y1, z1, x2, y2, z2;
        public int sizeX() { return Math.abs(x1 - x2) + 1; }
        public int sizeY() { return Math.abs(y1 - y2) + 1; }
        public int sizeZ() { return Math.abs(z1 - z2) + 1; }
    }

    private static final class Data { List<Area> areas = new ArrayList<>(); }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static Data data;

    private static Path file() { return Nightmatica.schematicsDir().resolve("areas.json"); }

    private static Data data() {
        if (data != null) return data;
        data = new Data();
        try {
            if (Files.exists(file())) {
                Data d = GSON.fromJson(Files.readString(file()), Data.class);
                if (d != null && d.areas != null) { d.areas.removeIf(a -> a == null || a.name == null || a.world == null || a.dimension == null); data = d; }
            }
        } catch (Exception e) {
            Nightmatica.LOG.warn("Could not read areas.json", e);
            try { Files.copy(file(), file().resolveSibling("areas.broken.json"), java.nio.file.StandardCopyOption.REPLACE_EXISTING); } catch (Exception ignored) {}
        }
        return data;
    }

    private static void store() {
        try { Files.writeString(file(), GSON.toJson(data())); }
        catch (Exception e) { Nightmatica.LOG.warn("Could not write areas.json", e); Nightmatica.bad("The area could not be written to disk."); }
    }

    private static String world() {
        Minecraft mc = Minecraft.getInstance();
        var sp = mc.getSingleplayerServer();
        if (sp != null) return "sp:" + sp.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).toAbsolutePath().normalize().getFileName();
        var s = mc.getCurrentServer();
        return s == null ? "?" : "mp:" + s.ip;
    }

    /** Areas of this world, newest first. */
    public static List<Area> here() {
        String w = world();
        List<Area> l = new ArrayList<>();
        for (Area a : data().areas) if (a.world.equals(w)) l.add(0, a);
        return l;
    }

    /** Remembers the current selection; an area with the same name is replaced. */
    public static boolean save(String name) {
        name = name == null ? "" : name.trim();
        if (!Selection.complete()) { Nightmatica.bad("Select an area first."); return false; }
        if (name.isEmpty()) { Nightmatica.bad("Give the area a name."); return false; }
        Area a = new Area();
        a.name = name; a.world = world(); a.dimension = Selection.dimension;
        BlockPos p = Selection.min(), q = Selection.max();
        a.x1 = p.getX(); a.y1 = p.getY(); a.z1 = p.getZ(); a.x2 = q.getX(); a.y2 = q.getY(); a.z2 = q.getZ();
        data().areas.removeIf(o -> o.world.equals(a.world) && o.name.equalsIgnoreCase(a.name));
        data().areas.add(a);
        store();
        Nightmatica.good("Area \"" + name + "\" saved.");
        return true;
    }

    public static void select(Area a) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        if (!MC.dim(mc.level).equals(a.dimension)) { Nightmatica.bad("\"" + a.name + "\" is in " + a.dimension.replace("minecraft:", "") + ". Go there to select it."); return; }
        Selection.set(new BlockPos(a.x1, a.y1, a.z1), new BlockPos(a.x2, a.y2, a.z2));
        Nightmatica.good("Selected \"" + a.name + "\".");
    }

    public static void delete(Area a) { data().areas.remove(a); store(); }

    public static Area find(String name) {
        for (Area a : here()) if (a.name.equalsIgnoreCase(name)) return a;
        return null;
    }
}
