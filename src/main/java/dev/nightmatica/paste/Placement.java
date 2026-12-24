package dev.nightmatica.paste;

import dev.nightmatica.compat.Nbts;
import dev.nightmatica.io.EntityFix;
import dev.nightmatica.schematic.Clip;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

import java.nio.file.Path;

/**
 * A loaded schematic placed in the world: where its corner goes, plus rotation and mirroring.
 * Mirror is applied first, then rotation (same order as vanilla structures).
 * LEFT_RIGHT flips the Z axis, FRONT_BACK flips the X axis (vanilla meaning).
 */
public final class Placement {
    public final Clip clip;
    public final Path file;
    public final String name;
    public BlockPos origin;
    public Rotation rotation = Rotation.NONE;
    public Mirror mirror = Mirror.NONE;
    private BlockState[] transformedCache;
    private Rotation cacheRot;
    private Mirror cacheMir;

    public Placement(Clip clip, Path file, BlockPos origin) {
        this.clip = clip;
        this.file = file;
        this.name = clip.meta.name;
        this.origin = origin;
    }

    public boolean swapsXZ() { return rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90; }
    public int sizeX() { return swapsXZ() ? clip.sizeZ : clip.sizeX; }
    public int sizeY() { return clip.sizeY; }
    public int sizeZ() { return swapsXZ() ? clip.sizeX : clip.sizeZ; }
    public BlockPos min() { return origin; }
    public BlockPos max() { return origin.offset(sizeX() - 1, sizeY() - 1, sizeZ() - 1); }

    public void rotate(Rotation by) { rotation = rotation.getRotated(by); }

    public void toggleMirror(Mirror m) {
        if (mirror == Mirror.NONE) mirror = m;
        else if (mirror == m) mirror = Mirror.NONE;
        else {
            // Mirroring on both axes equals a 180° turn.
            mirror = Mirror.NONE;
            rotation = rotation.getRotated(Rotation.CLOCKWISE_180);
        }
    }

    /** Palette after mirror + rotation, computed once per change. */
    public synchronized BlockState[] transformedPalette() {
        if (transformedCache == null || cacheRot != rotation || cacheMir != mirror || transformedCache.length != clip.palette.size()) {
            int n = clip.palette.size();
            BlockState[] out = new BlockState[n];
            for (int i = 0; i < n; i++) out[i] = clip.palette.get(i).mirror(mirror).rotate(rotation);
            transformedCache = out;
            cacheRot = rotation;
            cacheMir = mirror;
        }
        return transformedCache;
    }

    /** Target-relative (x, z) -> source-relative, writes into out[0], out[1]. */
    public void inverse(int a, int b, int[] out) {
        int W = clip.sizeX, L = clip.sizeZ;
        int x, z;
        switch (rotation) {
            case CLOCKWISE_90 -> { x = b; z = L - 1 - a; }
            case CLOCKWISE_180 -> { x = W - 1 - a; z = L - 1 - b; }
            case COUNTERCLOCKWISE_90 -> { x = W - 1 - b; z = a; }
            default -> { x = a; z = b; }
        }
        if (mirror == Mirror.FRONT_BACK) x = W - 1 - x;
        else if (mirror == Mirror.LEFT_RIGHT) z = L - 1 - z;
        out[0] = x;
        out[1] = z;
    }

    /** Source-relative block (x, z) -> target-relative. */
    public void forward(int x, int z, int[] out) {
        int W = clip.sizeX, L = clip.sizeZ;
        if (mirror == Mirror.FRONT_BACK) x = W - 1 - x;
        else if (mirror == Mirror.LEFT_RIGHT) z = L - 1 - z;
        switch (rotation) {
            case CLOCKWISE_90 -> { out[0] = L - 1 - z; out[1] = x; }
            case CLOCKWISE_180 -> { out[0] = W - 1 - x; out[1] = L - 1 - z; }
            case COUNTERCLOCKWISE_90 -> { out[0] = z; out[1] = W - 1 - x; }
            default -> { out[0] = x; out[1] = z; }
        }
    }

    /** World position of a source-relative block. */
    public BlockPos toWorld(int x, int y, int z) {
        int[] o = new int[2];
        forward(x, z, o);
        return origin.offset(o[0], y, o[1]);
    }

    /** Continuous position (entities): source-relative -> world. */
    public double[] toWorld(double x, double y, double z) {
        double W = clip.sizeX, L = clip.sizeZ;
        if (mirror == Mirror.FRONT_BACK) x = W - x;
        else if (mirror == Mirror.LEFT_RIGHT) z = L - z;
        double ax, az;
        switch (rotation) {
            case CLOCKWISE_90 -> { ax = L - z; az = x; }
            case CLOCKWISE_180 -> { ax = W - x; az = L - z; }
            case COUNTERCLOCKWISE_90 -> { ax = z; az = W - x; }
            default -> { ax = x; az = z; }
        }
        return new double[]{origin.getX() + ax, origin.getY() + y, origin.getZ() + az};
    }

    public float transformYaw(float yaw) {
        if (mirror == Mirror.LEFT_RIGHT) yaw = 180f - yaw;
        else if (mirror == Mirror.FRONT_BACK) yaw = -yaw;
        yaw += switch (rotation) {
            case CLOCKWISE_90 -> 90f;
            case CLOCKWISE_180 -> 180f;
            case COUNTERCLOCKWISE_90 -> 270f;
            default -> 0f;
        };
        return net.minecraft.util.Mth.wrapDegrees(yaw);
    }

    public Direction transform(Direction d) { return rotation.rotate(mirror.mirror(d)); }

    /** Entity NBT moved into the world: absolute Pos, block_pos, Rotation and facing all transformed. */
    public CompoundTag worldEntity(CompoundTag src) {
        CompoundTag t = src.copy();
        ListTag pos = Nbts.getListOrEmpty(t, "Pos");
        double[] w = toWorld(Nbts.getDoubleOr(pos, 0, 0), Nbts.getDoubleOr(pos, 1, 0), Nbts.getDoubleOr(pos, 2, 0));
        ListTag np = new ListTag();
        np.add(DoubleTag.valueOf(w[0])); np.add(DoubleTag.valueOf(w[1])); np.add(DoubleTag.valueOf(w[2]));
        t.put("Pos", np);
        int[] bp = EntityFix.blockPos(t);
        if (bp != null) {
            BlockPos p = toWorld(bp[0], bp[1], bp[2]);
            EntityFix.setBlockPos(t, p.getX(), p.getY(), p.getZ());
        }
        ListTag rot = Nbts.getListOrEmpty(t, "Rotation");
        if (rot.size() == 2) {
            ListTag nr = new ListTag();
            nr.add(FloatTag.valueOf(transformYaw(Nbts.getFloatOr(rot, 0, 0))));
            nr.add(FloatTag.valueOf(Nbts.getFloatOr(rot, 1, 0)));
            t.put("Rotation", nr);
        }
        if (t.contains("Facing")) {
            Direction d = Direction.from3DDataValue(Nbts.getByteOr(t, "Facing", (byte) 0));
            t.put("Facing", ByteTag.valueOf((byte) transform(d).get3DDataValue()));
        }
        if (t.contains("facing")) {
            Direction d = Direction.from2DDataValue(Nbts.getByteOr(t, "facing", (byte) 0));
            t.put("facing", ByteTag.valueOf((byte) transform(d).get2DDataValue()));
        }
        t.remove("UUID");
        ListTag passengers = Nbts.getListOrEmpty(t, "Passengers");
        if (!passengers.isEmpty()) {
            ListTag np2 = new ListTag();
            for (var p : passengers) if (p instanceof CompoundTag pc) np2.add(worldEntity(pc));
            t.put("Passengers", np2);
        }
        return t;
    }
}
