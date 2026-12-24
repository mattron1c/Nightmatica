package dev.nightmatica.capture;

import dev.nightmatica.compat.MC;
import dev.nightmatica.compat.Nbts;
import dev.nightmatica.NmConfig;
import dev.nightmatica.Nightmatica;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * On a server the client is never told what is inside chests, so a client-side save would store them
 * empty. Container Memory remembers the contents of every container you open (chests, barrels,
 * shulkers, hoppers, furnaces, ...) and puts them into the schematic when you save. Kept per server.
 */
public final class ContainerMemory {
    private ContainerMemory() {}

    private static final Map<String, Map<Long, ListTag>> MEM = new HashMap<>();
    private static BlockPos lastClicked, watchedPos;
    private static long lastClickedAt;
    private static AbstractContainerMenu watched;
    private static int watchTicks;
    private static String loadedFor = "";
    private static boolean dirty;

    public static void onUseBlock(BlockPos pos) {
        lastClicked = pos.immutable();
        lastClickedAt = System.currentTimeMillis();
    }

    private static String dim() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? "" : MC.dim(mc.level);
    }

    public static ListTag get(String dim, BlockPos pos) {
        Map<Long, ListTag> m = MEM.get(dim);
        return m == null ? null : m.get(pos.asLong());
    }

    public static int size() {
        int n = 0;
        for (Map<Long, ListTag> m : MEM.values()) n += m.size();
        return n;
    }

    public static void clear() {
        MEM.clear();
        dirty = true;
        save();
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (!NmConfig.get().containerMemory || mc.level == null || mc.player == null) return;
        ensureLoaded();
        if (!(MC.screen() instanceof AbstractContainerScreen<?> scr)) {
            watched = null;
            return;
        }
        AbstractContainerMenu menu = scr.getMenu();
        if (menu != watched) {
            watched = menu;
            watchTicks = 0;
            // only the window that opens right after the click belongs to that block, not a later server menu
            watchedPos = System.currentTimeMillis() - lastClickedAt < 3_000 ? lastClicked : null;
            lastClicked = null;
        }
        // Re-read a few times: the content packet arrives a tick after the screen opens, and the player may move items.
        if (++watchTicks % 10 != 3) return;
        if (watchedPos == null) return;
        BlockEntity be = mc.level.getBlockEntity(watchedPos);
        if (be == null) return;
        BlockState st = be.getBlockState();

        ListTag all = new ListTag();
        int count = 0;
        for (Slot s : menu.slots) {
            if (s.container instanceof Inventory) continue;
            int idx = s.getContainerSlot();
            count = Math.max(count, idx + 1);
            ItemStack stack = s.getItem();
            if (stack.isEmpty()) continue;
            Tag t = ItemStack.CODEC.encodeStart(mc.level.registryAccess().createSerializationContext(NbtOps.INSTANCE), stack).result().orElse(null);
            if (!(t instanceof CompoundTag ct)) continue;
            ct.put("Slot", ByteTag.valueOf((byte) idx));
            all.add(ct);
        }
        Map<Long, ListTag> m = MEM.computeIfAbsent(dim(), k -> new HashMap<>());
        if (count > 27 && st.getBlock() instanceof ChestBlock && st.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            // Double chest: slots 0-26 belong to the RIGHT-type half, 27-53 to the LEFT-type half.
            BlockPos other = watchedPos.relative(ChestBlock.getConnectedDirection(st));
            boolean clickedFirst = st.getValue(ChestBlock.TYPE) == ChestType.RIGHT;
            ListTag a = new ListTag(), b = new ListTag();
            for (Tag t : all) {
                CompoundTag c = (CompoundTag) t;
                int slot = Nbts.getByteOr(c, "Slot", (byte) 0) & 255;
                CompoundTag cc = c.copy();
                if (slot < 27) a.add(cc);
                else { cc.putByte("Slot", (byte) (slot - 27)); b.add(cc); }
            }
            m.put((clickedFirst ? watchedPos : other).asLong(), a);
            m.put((clickedFirst ? other : watchedPos).asLong(), b);
        } else {
            m.put(watchedPos.asLong(), all);
        }
        dirty = true;
    }

    // ---- persistence (one file per server) ----

    private static String serverKey() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getSingleplayerServer() != null) return "singleplayer";
        var sd = mc.getCurrentServer();
        String ip = sd == null ? "unknown" : sd.ip;
        return ip.replaceAll("[^a-zA-Z0-9._-]", "_");
    }

    private static Path file() {
        return Nightmatica.schematicsDir().resolve(".memory").resolve(serverKey() + ".nbt");
    }

    private static void ensureLoaded() {
        String k = serverKey();
        if (k.equals(loadedFor)) return;
        save();
        loadedFor = k;
        MEM.clear();
        try {
            Path f = file();
            if (!Files.exists(f)) return;
            CompoundTag root = NbtIo.readCompressed(f, NbtAccounter.unlimitedHeap());
            for (String d : Nbts.keySet(root)) {
                CompoundTag dt = Nbts.getCompoundOrEmpty(root, d);
                Map<Long, ListTag> m = new HashMap<>();
                for (String p : Nbts.keySet(dt)) {
                    try { m.put(Long.parseLong(p), Nbts.getListOrEmpty(dt, p)); } catch (NumberFormatException ignored) {}
                }
                MEM.put(d, m);
            }
        } catch (Exception e) {
            Nightmatica.LOG.warn("Could not read container memory", e);
        }
    }

    public static void save() {
        if (!dirty || loadedFor.isEmpty()) return;
        dirty = false;
        try {
            CompoundTag root = new CompoundTag();
            for (var e : MEM.entrySet()) {
                CompoundTag dt = new CompoundTag();
                for (var p : e.getValue().entrySet()) dt.put(Long.toString(p.getKey()), p.getValue());
                root.put(e.getKey(), dt);
            }
            Path f = Nightmatica.schematicsDir().resolve(".memory").resolve(loadedFor + ".nbt");
            Files.createDirectories(f.getParent());
            NbtIo.writeCompressed(root, f);
        } catch (Exception e) {
            Nightmatica.LOG.warn("Could not save container memory", e);
        }
    }

    /** Fills in remembered items when the client-side block entity has none. */
    public static void merge(String dim, BlockPos worldPos, CompoundTag beTag) {
        ListTag items = get(dim, worldPos);
        if (items == null) return;
        ListTag cur = Nbts.getListOrEmpty(beTag, "Items");
        if (!cur.isEmpty()) return;
        beTag.put("Items", items.copy());
    }
}
