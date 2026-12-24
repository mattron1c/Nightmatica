package dev.nightmatica.srv;

import com.sk89q.worldedit.WorldEdit;
import dev.nightmatica.srv.cmd.NightCommand;
import dev.nightmatica.srv.format.Env;
import dev.nightmatica.srv.format.NightFormats;
import dev.nightmatica.srv.net.NetHandler;
import dev.nightmatica.srv.net.Uploads;
import dev.nightmatica.srv.opt.Optimizer;
import dev.nightmatica.srv.paste.PasteService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.nio.file.Path;
import java.util.UUID;

/**
 * NightmaticaSRV: the server half of Nightmatica. Hooks into FastAsyncWorldEdit to add the .nightmatic and
 * .litematic formats, receives schematics uploaded from the mod, pastes them through FAWE's own edit
 * sessions (no chat commands, so nothing can overflow), and adds QOL commands plus a few strictly
 * Bukkit-API server optimizations that never touch packets.
 */
public final class NightmaticaSRV extends JavaPlugin {
    private static NightmaticaSRV instance;
    public Conf conf;
    public Uploads uploads;
    public PasteService pastes;
    public NetHandler net;
    public Optimizer optimizer;

    public static NightmaticaSRV get() { return instance; }

    @Override
    public void onEnable() {
        if (!Bukkit.getMessenger().getIncomingChannelRegistrations("nightmatica:main").isEmpty()) {
            getLogger().severe("Another Nightmatica server plugin (an old FAWE-Night jar?) is already running. Remove it; NightmaticaSRV replaces it.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        instance = this;
        saveDefaultConfig();
        reloadConf();
        Env.log = getLogger();
        Env.tmpDir = getDataFolder().toPath().resolve("tmp");
        NightFormats.register();

        pastes = new PasteService(this);
        uploads = new Uploads(this);
        net = new NetHandler(this);
        net.register();
        optimizer = new Optimizer(this);
        optimizer.start();

        NightCommand cmd = new NightCommand(this);
        PluginCommand pc = getCommand("nightmaticasrv");
        if (pc != null) {
            pc.setExecutor(cmd);
            pc.setTabCompleter(cmd);
        }
        getServer().getPluginManager().registerEvents(net, this);
        getServer().getPluginManager().registerEvents(optimizer, this);

        // housekeeping once start-up has settled: old Nightmatica .schem fixes, upload expiry
        Bukkit.getScheduler().runTaskLaterAsynchronously(this, () -> {
            if (conf.fixOldSchematics) SchemUpgrader.run(this, null);
            uploads.expire();
        }, 20L * 15);
        Bukkit.getScheduler().runTaskTimerAsynchronously(this, uploads::expire, 20L * 3600 * 6, 20L * 3600 * 6);
        getLogger().info("NightmaticaSRV " + getPluginMeta().getVersion() + " ready - .nightmatic and .litematic registered with FAWE");
    }

    @Override
    public void onDisable() {
        if (optimizer != null) optimizer.stop();
        if (uploads != null) uploads.shutdown();
        if (pastes != null) pastes.shutdown();
        if (net != null) net.unregister();
        Env.shutdown();
        instance = null;
    }

    public void reloadConf() {
        reloadConfig();
        conf = new Conf(getConfig());
        int t = conf.threads > 0 ? conf.threads : Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
        if (t != Env.threads) {
            Env.shutdown();
            Env.threads = t;
        }
        Env.compression = Math.max(1, Math.min(9, conf.compression));
        if (pastes != null) pastes.configure();
    }

    /** FAWE's schematics folder. */
    public static Path schematicsDir() {
        WorldEdit we = WorldEdit.getInstance();
        return we.getWorkingDirectoryPath(we.getConfiguration().saveDir).toAbsolutePath().normalize();
    }

    /** Folder a player's schematics live in (their own sub-folder when FAWE uses per-player schematics). */
    public static Path playerDir(UUID player) {
        Path base = schematicsDir();
        boolean perPlayer = false;
        try {
            perPlayer = com.fastasyncworldedit.core.configuration.Settings.settings().PATHS.PER_PLAYER_SCHEMATICS;
        } catch (Throwable ignored) {}
        return perPlayer && player != null ? base.resolve(player.toString()) : base;
    }

    /** Resolves a user-given name inside the allowed folder; null if it escapes it. */
    public static File resolve(UUID player, String name, boolean admin) {
        Path base = admin ? schematicsDir() : playerDir(player);
        Path p = base.resolve(name.replace('\\', '/')).toAbsolutePath().normalize();
        if (!p.startsWith(base)) return null;
        if (!p.toFile().exists() && admin && player != null) {
            Path own = playerDir(player).resolve(name).toAbsolutePath().normalize();
            if (own.startsWith(base) && own.toFile().exists()) return own.toFile();
        }
        if (!p.toFile().exists()) {
            // allow leaving out the extension, like //schem load
            for (String ext : new String[]{".nightmatic", ".schem", ".litematic", ".schematic"}) {
                File f = new File(p + ext);
                if (f.isFile()) return f;
            }
        }
        return p.toFile();
    }

    // ---------------------------------------------------------------- messages

    private static final MiniMessage MM = MiniMessage.miniMessage();
    public static final String PREFIX = "<gradient:#8f7dff:#d3b6ff>NightmaticaSRV</gradient> <dark_gray>»</dark_gray> ";

    public static Component mm(String s) { return MM.deserialize(s); }

    public static String esc(String s) { return MM.escapeTags(s == null ? "" : s); }

    public static void msg(CommandSender to, String miniMessage) {
        if (to != null) to.sendMessage(mm(PREFIX + miniMessage));
    }

    public static void msg(UUID player, String miniMessage) {
        Player p = Bukkit.getPlayer(player);
        if (p != null) msg(p, miniMessage);
    }

    public static void sync(Runnable r) {
        NightmaticaSRV f = instance;
        if (f == null) return;
        if (Bukkit.isPrimaryThread()) r.run();
        else Bukkit.getScheduler().runTask(f, r);
    }

    public static String bytes(long b) {
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format("%.1f KB", b / 1024.0);
        if (b < 1024L * 1024 * 1024) return String.format("%.1f MB", b / (1024.0 * 1024));
        return String.format("%.2f GB", b / (1024.0 * 1024 * 1024));
    }

    /** Typed view of config.yml. */
    public static final class Conf {
        public final long maxUpload;
        public final String uploadFolder;
        public final int expireDays, uploadsPerPlayer;
        public final int pasteConcurrent;
        public final double waitMspt;
        public final boolean adminUnlimited, bossbar, fastPaste;
        public final int threads, compression;
        public final long cacheMaxBlocks, cacheMaxEntryBlocks;
        public final int cacheMaxEntries, cacheMinutes;
        public final com.fastasyncworldedit.core.extent.processor.lighting.RelightMode relight;
        public final boolean fixOldSchematics;
        public final boolean optEnabled, dynamicSend, joinRamp, preload;
        public final double highMspt, lowMspt;
        public final int minSend, afkMinutes, preloadSeconds, preloadPerTick, combatSeconds;

        Conf(FileConfiguration c) {
            maxUpload = Math.max(1, c.getLong("uploads.max-size-mb", 512)) * 1024 * 1024;
            uploadFolder = c.getString("uploads.folder", "uploads").replace("..", "");
            expireDays = c.getInt("uploads.expire-days", 0);
            uploadsPerPlayer = Math.max(1, c.getInt("uploads.per-player", 1));
            pasteConcurrent = Math.max(1, c.getInt("paste.concurrent", 1));
            waitMspt = c.getDouble("paste.wait-mspt", 45);
            adminUnlimited = c.getBoolean("paste.admin-unlimited", true);
            bossbar = c.getBoolean("paste.bossbar", true);
            fastPaste = c.getBoolean("paste.fast", true);
            threads = c.getInt("formats.threads", 0);
            cacheMaxBlocks = Math.max(0, c.getLong("paste.cache.max-blocks", 16_000_000L));
            cacheMaxEntryBlocks = Math.max(0, c.getLong("paste.cache.max-blocks-per-file", 8_000_000L));
            cacheMaxEntries = Math.max(0, c.getInt("paste.cache.max-files", 4));
            cacheMinutes = Math.max(1, c.getInt("paste.cache.minutes", 10));
            com.fastasyncworldedit.core.extent.processor.lighting.RelightMode mode = null;
            String light = c.getString("paste.relight", "fawe").toUpperCase(java.util.Locale.ROOT);
            if (!light.equals("FAWE")) {
                try {
                    mode = com.fastasyncworldedit.core.extent.processor.lighting.RelightMode.valueOf(light);
                } catch (IllegalArgumentException ignored) {
                }
            }
            relight = mode;
            compression = c.getInt("formats.compression", 6);
            fixOldSchematics = c.getBoolean("upgrade.fix-old-schematics", true);
            optEnabled = c.getBoolean("optimizer.enabled", true);
            dynamicSend = c.getBoolean("optimizer.dynamic-send-distance", true);
            highMspt = c.getDouble("optimizer.high-mspt", 45);
            lowMspt = c.getDouble("optimizer.low-mspt", 35);
            minSend = Math.max(2, c.getInt("optimizer.min-send-distance", 6));
            joinRamp = c.getBoolean("optimizer.join-ramp", true);
            afkMinutes = c.getInt("optimizer.afk-minutes", 5);
            preload = c.getBoolean("optimizer.predictive-preload", true);
            preloadSeconds = Math.max(1, c.getInt("optimizer.preload-seconds-ahead", 3));
            preloadPerTick = Math.max(1, c.getInt("optimizer.preload-chunks-per-tick", 4));
            combatSeconds = c.getInt("optimizer.combat-seconds", 15);
        }
    }
}
