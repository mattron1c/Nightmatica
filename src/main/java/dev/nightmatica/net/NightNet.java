package dev.nightmatica.net;

import dev.nightmatica.compat.MC;
import dev.nightmatica.Nightmatica;
//#if MC >= 260100
import net.fabricmc.fabric.api.client.networking.v1.ServerboundPlayChannelEvents;
//#else
import net.fabricmc.fabric.api.client.networking.v1.C2SPlayChannelEvents;
//#endif
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.io.*;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Talks to the FAWE-Night server plugin over the plugin channel nightmatica:main. When the server has
 * it, pastes are uploaded and run server-side through FAWE instead of thousands of chat commands.
 */
public final class NightNet {
    private NightNet() {}

    public static final int PROTO = 1;
    public static final int CHUNK = 30_000;

    public static final int C_HELLO = 1, C_QUERY = 2, C_BEGIN = 3, C_CHUNK = 4, C_END = 5, C_CANCEL = 6, C_UNDO = 7, C_PASTE_STORED = 8;
    public static final int S_HELLO = 1, S_HAVE = 2, S_ACK = 3, S_PROGRESS = 4, S_DONE = 5;
    public static final int ACT_STORE = 0, ACT_LOAD = 1, ACT_PASTE = 2;
    public static final int PERM_UPLOAD = 1, PERM_PASTE = 2, PERM_ADMIN = 4;
    public static final int F_AIR = 1, F_ENTITIES = 2, F_BIOMES = 4, F_AT_ORIGIN = 8;

    public record Raw(byte[] data) implements CustomPacketPayload {
        public static final Type<Raw> TYPE = new Type<>(MC.id("main"));
        public static final StreamCodec<FriendlyByteBuf, Raw> CODEC = StreamCodec.of(
                (buf, v) -> buf.writeBytes(v.data),
                buf -> {
                    byte[] b = new byte[buf.readableBytes()];
                    buf.readBytes(b);
                    return new Raw(b);
                });
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    /** What the server told us in HELLO; null when the server has no FAWE-Night. */
    public record Backend(int proto, String version, int maxUploadMB, int perms) {
        public boolean canUpload() { return (perms & PERM_UPLOAD) != 0; }
        public boolean canPaste() { return (perms & PERM_PASTE) != 0 && canUpload(); }
    }

    private static volatile Backend backend;
    /** Running upload/paste jobs by id; messages are routed to them. */
    static final Map<Long, ServerJob> JOBS = new ConcurrentHashMap<>();
    /** Server pastes that /nightmatica undo should revert server-side (newest first). */
    public static int serverUndos;

    public static Backend backend() { return backend; }
    public static boolean available() { return backend != null; }

    public static void register() {
        try {
            //#if MC >= 260100
            PayloadTypeRegistry.serverboundPlay().register(Raw.TYPE, Raw.CODEC);
            PayloadTypeRegistry.clientboundPlay().register(Raw.TYPE, Raw.CODEC);
            //#else
            PayloadTypeRegistry.playC2S().register(Raw.TYPE, Raw.CODEC);
            PayloadTypeRegistry.playS2C().register(Raw.TYPE, Raw.CODEC);
            //#endif
        } catch (IllegalArgumentException alreadyRegistered) {
            // registered by an earlier init (dev reload)
        }
        ClientPlayNetworking.registerGlobalReceiver(Raw.TYPE, (payload, ctx) -> {
            try {
                handle(payload.data());
            } catch (Throwable t) {
                Nightmatica.LOG.warn("Bad FAWE-Night message", t);
            }
        });
        ClientPlayConnectionEvents.JOIN.register((h, sender, mc) -> {
            reset();
            if (ClientPlayNetworking.canSend(Raw.TYPE)) hello();
        });
        //#if MC >= 260100
        ServerboundPlayChannelEvents.REGISTER.register(
        //#else
        C2SPlayChannelEvents.REGISTER.register(
        //#endif
                (h, sender, mc, channels) -> {
            if (channels.contains(Raw.TYPE.id()) && backend == null) hello();
        });
        ClientPlayConnectionEvents.DISCONNECT.register((h, mc) -> reset());
    }

    private static void reset() {
        backend = null;
        serverUndos = 0;
        for (ServerJob j : JOBS.values()) j.lost();
        JOBS.clear();
    }

    private static void hello() {
        send(o -> { o.writeByte(C_HELLO); o.writeInt(PROTO); });
    }

    public interface Body { void write(DataOutputStream o) throws IOException; }

    public static boolean send(Body b) {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream(64);
            DataOutputStream o = new DataOutputStream(bo);
            b.write(o);
            o.flush();
            ClientPlayNetworking.send(new Raw(bo.toByteArray()));
            return true;
        } catch (Throwable t) {
            Nightmatica.LOG.warn("Could not send to FAWE-Night", t);
            return false;
        }
    }

    public static void undo() {
        send(o -> o.writeByte(C_UNDO));
        if (serverUndos > 0) serverUndos--;
    }

    private static void handle(byte[] data) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
        int type = in.readUnsignedByte();
        if (type == S_HELLO) {
            boolean first = backend == null;
            backend = new Backend(in.readInt(), in.readUTF(), in.readInt(), in.readUnsignedByte());
            if (first) Nightmatica.LOG.info("FAWE-Night {} found on this server (perms {})", backend.version(), backend.perms());
            return;
        }
        long id = in.readLong();
        ServerJob j = JOBS.get(id);
        if (type == S_DONE && j == null) {
            // e.g. a server-side /fn undo answer
            boolean ok = in.readBoolean();
            String msg = in.readUTF();
            if (!msg.isEmpty()) { if (ok) Nightmatica.good(msg); else Nightmatica.bad(msg); }
            return;
        }
        if (j == null) return;
        switch (type) {
            case S_HAVE -> j.onHave(in.readBoolean(), in.readUTF());
            case S_ACK -> j.onAck(in.readInt());
            case S_PROGRESS -> j.onProgress(in.readFloat(), in.readUTF());
            case S_DONE -> j.onDone(in.readBoolean(), in.readUTF());
            default -> {}
        }
    }
}
