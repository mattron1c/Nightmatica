package dev.nightmatica;

import dev.nightmatica.compat.MC;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Shared constants, folders, worker threads and chat output. */
public final class Nightmatica {
    private Nightmatica() {}

    public static final String MOD_ID = "nightmatica";
    public static final Logger LOG = LoggerFactory.getLogger("Nightmatica");
    public static final String VERSION = FabricLoader.getInstance().getModContainer(MOD_ID)
            .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("dev");

    public static Path gameDir() { return FabricLoader.getInstance().getGameDir(); }

    /** Nightmatica's own schematic folder: .minecraft/nightmatica */
    public static Path schematicsDir() {
        Path p = gameDir().resolve("nightmatica");
        try { Files.createDirectories(p); } catch (Exception ignored) {}
        return p;
    }

    /** Litematica's folder (.minecraft/schematics), shown as a second source in the library. */
    public static Path litematicaDir() { return gameDir().resolve("schematics"); }

    /** WorldEdit client-side folder, if the user has one. */
    public static Path worldEditDir() { return gameDir().resolve("config").resolve("worldedit").resolve("schematics"); }

    public static boolean litematicaInstalled() { return FabricLoader.getInstance().isModLoaded("litematica"); }

    // ---- workers ----

    private static ThreadPoolExecutor pool;

    /** Background pool for packing sections, compression and file IO. Low priority so the game stays smooth. */
    public static synchronized ExecutorService pool() {
        int n = NmConfig.get().threads();
        if (pool == null || pool.getCorePoolSize() != n) {
            if (pool != null) pool.shutdown();
            AtomicInteger c = new AtomicInteger();
            pool = new ThreadPoolExecutor(n, n, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
                Thread t = new Thread(r, "Nightmatica-Worker-" + c.incrementAndGet());
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });
            pool.allowCoreThreadTimeOut(true);
        }
        return pool;
    }

    /** Single thread for whole-file jobs (each one fans out to {@link #pool()} itself). */
    private static ExecutorService io;

    public static synchronized ExecutorService io() {
        if (io == null) {
            io = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "Nightmatica-IO");
                t.setDaemon(true);
                return t;
            });
        }
        return io;
    }

    // ---- chat ----

    public static final int ACCENT = 0xB48CFF, ACCENT2 = 0x6FD3FF, GOOD = 0x7CE0A8, BAD = 0xFF6B81, WARN = 0xFFC46B, TEXT = 0xD8D4F0, MUTED = 0x8F8AA8;

    public static MutableComponent prefix() {
        MutableComponent c = Component.empty();
        String s = "Nightmatica";
        for (int i = 0; i < s.length(); i++) {
            float t = i / (float) (s.length() - 1);
            c.append(Component.literal(String.valueOf(s.charAt(i))).withStyle(Style.EMPTY.withColor(TextColor.fromRgb(lerp(ACCENT, ACCENT2, t))).withBold(true)));
        }
        return Component.literal("☾ ").withStyle(Style.EMPTY.withColor(ACCENT)).append(c).append(Component.literal(" » ").withStyle(ChatFormatting.DARK_GRAY));
    }

    public static void msg(String text) { msg(text, TEXT); }
    public static void good(String text) { msg(text, GOOD); }
    public static void bad(String text) { msg(text, BAD); }
    public static void warn(String text) { msg(text, WARN); }

    public static void msg(String text, int color) {
        send(prefix().append(Component.literal(text).withStyle(Style.EMPTY.withColor(color))));
        // chat is hidden while the menu is open, so the menu shows the same message as a toast
        Minecraft.getInstance().execute(() -> dev.nightmatica.gui.Toasts.push(text, 0xFF000000 | color));
    }

    public static void send(Component c) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.player != null) MC.chat(c);
            else LOG.info(c.getString());
        });
    }

    public static int lerp(int a, int b, float t) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return ((int) (ar + (br - ar) * t) << 16) | ((int) (ag + (bg - ag) * t) << 8) | (int) (ab + (bb - ab) * t);
    }
}
