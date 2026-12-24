package dev.nightmatica.srv.net;

import dev.nightmatica.srv.NightmaticaSRV;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.*;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Plugin-message channel to the Nightmatica mod. A plain Bukkit plugin channel: it does not hook Netty
 * or rewrite packets, so ProtocolLib, ViaVersion and anticheats see nothing unusual.
 */
public final class NetHandler implements PluginMessageListener, Listener {
    private final NightmaticaSRV plugin;
    /** Players whose client answered HELLO (they run the mod). */
    private final Set<UUID> modded = ConcurrentHashMap.newKeySet();

    public NetHandler(NightmaticaSRV plugin) { this.plugin = plugin; }

    public void register() {
        var m = Bukkit.getMessenger();
        m.registerOutgoingPluginChannel(plugin, Proto.CHANNEL);
        m.registerIncomingPluginChannel(plugin, Proto.CHANNEL, this);
    }

    public void unregister() {
        var m = Bukkit.getMessenger();
        m.unregisterIncomingPluginChannel(plugin, Proto.CHANNEL, this);
        m.unregisterOutgoingPluginChannel(plugin, Proto.CHANNEL);
    }

    public boolean hasMod(Player p) { return modded.contains(p.getUniqueId()); }
    public int moddedCount() { return modded.size(); }

    @EventHandler
    public void onRegister(PlayerRegisterChannelEvent e) {
        if (Proto.CHANNEL.equals(e.getChannel())) sendHello(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        modded.remove(e.getPlayer().getUniqueId());
        plugin.uploads.cancelAll(e.getPlayer().getUniqueId());
    }

    public static int perms(Player p) {
        int b = 0;
        if (p.hasPermission("nightmatica.upload")) b |= Proto.PERM_UPLOAD;
        if (p.hasPermission("nightmatica.paste")) b |= Proto.PERM_PASTE;
        if (p.hasPermission("nightmatica.admin")) b |= Proto.PERM_ADMIN;
        return b;
    }

    public void sendHello(Player p) {
        send(p, o -> {
            o.writeByte(Proto.S_HELLO);
            o.writeInt(Proto.VERSION);
            o.writeUTF(plugin.getPluginMeta().getVersion());
            o.writeInt((int) (plugin.conf.maxUpload >> 20));
            o.writeByte(perms(p));
        });
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!Proto.CHANNEL.equals(channel) || message.length == 0) return;
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(message));
            int type = in.readUnsignedByte();
            UUID u = player.getUniqueId();
            switch (type) {
                case Proto.C_HELLO -> {
                    in.readInt();
                    modded.add(u);
                    sendHello(player);
                }
                case Proto.C_QUERY -> {
                    long id = in.readLong();
                    String name = in.readUTF();
                    long size = in.readLong(), crc = in.readLong();
                    String found = plugin.uploads.find(player, name, size, crc);
                    send(player, o -> {
                        o.writeByte(Proto.S_HAVE);
                        o.writeLong(id);
                        o.writeBoolean(found != null);
                        o.writeUTF(found == null ? "" : found);
                    });
                }
                case Proto.C_BEGIN -> {
                    long id = in.readLong();
                    String name = in.readUTF();
                    long size = in.readLong(), crc = in.readLong();
                    int action = in.readUnsignedByte();
                    Proto.PasteParams pp = Proto.PasteParams.read(in);
                    plugin.uploads.begin(player, id, name, size, crc, action, pp);
                }
                case Proto.C_CHUNK -> {
                    long id = in.readLong();
                    int seq = in.readInt();
                    byte[] data = in.readAllBytes();
                    plugin.uploads.chunk(player, id, seq, data);
                }
                case Proto.C_END -> plugin.uploads.end(player, in.readLong());
                case Proto.C_CANCEL -> plugin.uploads.cancel(u, in.readLong(), "Cancelled");
                case Proto.C_UNDO -> {
                    if (!player.hasPermission("nightmatica.paste")) return;
                    plugin.pastes.undo(player, (ok, msg) -> done(player, 0, ok, msg));
                }
                case Proto.C_PASTE_STORED -> {
                    long id = in.readLong();
                    String serverName = in.readUTF();
                    int action = in.readUnsignedByte();
                    Proto.PasteParams pp = Proto.PasteParams.read(in);
                    plugin.uploads.useStored(player, id, serverName, action, pp);
                }
                default -> {}
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Bad Nightmatica message from " + player.getName() + ": " + e);
        }
    }

    // ---------------------------------------------------------------- sending

    public interface Body { void write(DataOutputStream o) throws IOException; }

    public void send(Player p, Body b) {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(64);
            DataOutputStream o = new DataOutputStream(bo);
            b.write(o);
            o.flush();
            byte[] data = bo.toByteArray();
            NightmaticaSRV.sync(() -> {
                // the channel is gone while the module restarts
                if (p.isOnline() && org.bukkit.Bukkit.getMessenger().isOutgoingChannelRegistered(plugin, Proto.CHANNEL)) {
                    p.sendPluginMessage(plugin, Proto.CHANNEL, data);
                }
            });
        } catch (IOException ignored) {}
    }

    public void ack(Player p, long id, int seq) {
        send(p, o -> { o.writeByte(Proto.S_ACK); o.writeLong(id); o.writeInt(seq); });
    }

    public void progress(Player p, long id, float f, String text) {
        send(p, o -> { o.writeByte(Proto.S_PROGRESS); o.writeLong(id); o.writeFloat(f); o.writeUTF(text); });
    }

    public void done(Player p, long id, boolean ok, String msg) {
        send(p, o -> { o.writeByte(Proto.S_DONE); o.writeLong(id); o.writeBoolean(ok); o.writeUTF(msg == null ? "" : msg); });
    }
}
