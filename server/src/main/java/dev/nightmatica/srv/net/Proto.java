package dev.nightmatica.srv.net;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

/**
 * Wire protocol shared with the Nightmatica mod (channel nightmatica:main). Every message starts with
 * a type byte; strings are writeUTF, numbers big-endian.
 */
public final class Proto {
    private Proto() {}

    public static final String CHANNEL = "nightmatica:main";
    public static final int VERSION = 1;
    /** Raw bytes per CHUNK; keeps every serverbound packet well under Paper's 32 KiB limit. */
    public static final int CHUNK = 30_000;
    public static final int ACK_EVERY = 8;

    // client -> server
    public static final int C_HELLO = 1, C_QUERY = 2, C_BEGIN = 3, C_CHUNK = 4, C_END = 5, C_CANCEL = 6, C_UNDO = 7, C_PASTE_STORED = 8;
    // server -> client
    public static final int S_HELLO = 1, S_HAVE = 2, S_ACK = 3, S_PROGRESS = 4, S_DONE = 5;

    // upload actions
    public static final int ACT_STORE = 0, ACT_LOAD = 1, ACT_PASTE = 2;

    // permission bits in S_HELLO
    public static final int PERM_UPLOAD = 1, PERM_PASTE = 2, PERM_ADMIN = 4;

    // paste flags
    public static final int F_AIR = 1, F_ENTITIES = 2, F_BIOMES = 4, F_AT_ORIGIN = 8;

    /**
     * Where and how to paste. (x, y, z) is the world position of the MINIMUM corner of the placed,
     * already rotated/mirrored box - exactly what the mod's placement shows. rot = clockwise quarter
     * turns 0-3, mirror 0 none / 1 flip X (front-back) / 2 flip Z (left-right); mirror is applied first.
     */
    public record PasteParams(String world, int x, int y, int z, int rot, int mirror, int flags) {
        public boolean air() { return (flags & F_AIR) != 0; }
        public boolean entities() { return (flags & F_ENTITIES) != 0; }
        public boolean biomes() { return (flags & F_BIOMES) != 0; }
        public boolean atOrigin() { return (flags & F_AT_ORIGIN) != 0; }

        public static PasteParams read(DataInput in) throws IOException {
            return new PasteParams(in.readUTF(), in.readInt(), in.readInt(), in.readInt(),
                    in.readUnsignedByte() & 3, Math.min(2, in.readUnsignedByte()), in.readUnsignedByte());
        }

        public void write(DataOutput out) throws IOException {
            out.writeUTF(world);
            out.writeInt(x); out.writeInt(y); out.writeInt(z);
            out.writeByte(rot); out.writeByte(mirror); out.writeByte(flags);
        }
    }
}
