package dev.nightmatica.util;

import dev.nightmatica.compat.MC;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;

/** Sending server commands and probing what the server offers. */
public final class Cmd {
    private Cmd() {}

    /** Max length the vanilla server accepts for a command packet (FriendlyByteBuf.readUtf default). */
    public static final int MAX_LENGTH = 32767;

    /** Sends a command without the leading slash. Our commands never carry signed arguments. */
    public static boolean send(String command) {
        ClientPacketListener c = Minecraft.getInstance().getConnection();
        if (c == null || command.length() > MAX_LENGTH) return false;
        c.send(new ServerboundChatCommandPacket(command));
        return true;
    }

    /** True if the server's command tree (sent to us) contains this root literal, e.g. "/set" for WorldEdit. */
    public static boolean serverHas(String literal) {
        ClientPacketListener c = Minecraft.getInstance().getConnection();
        if (c == null) return false;
        CommandNode<?> n = c.getCommands().getRoot().getChild(literal);
        return n != null;
    }

    public static boolean isOp() {
        return MC.isOp();
    }

    /** WorldEdit or FastAsyncWorldEdit is on the server and we can use it. */
    public static boolean worldEdit() { return serverHas("/set") && serverHas("/pos1"); }

    public static boolean fawe() { return worldEdit() && (serverHas("fawe") || serverHas("/fast") || serverHas("fastasyncworldedit")); }
}
