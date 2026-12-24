package dev.nightmatica.capture;

import dev.nightmatica.compat.Ents;
import dev.nightmatica.compat.Nbts;
import dev.nightmatica.io.EntityFix;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

/** Entity / block-entity NBT capture with positions made relative to the selection corner. */
public final class EntityGrab {
    private EntityGrab() {}

    /** 0 = none, 1 = decorations (item frames, paintings, armor stands, minecarts, displays...), 2 = everything but players. */
    public static boolean wanted(Entity e, int mode) {
        if (mode <= 0 || e instanceof Player || e.isRemoved()) return false;
        if (mode >= 2) return true;
        return !(e instanceof Mob) && !(e instanceof ItemEntity) && !(e instanceof Projectile) && !(e instanceof ExperienceOrb);
    }

    public static CompoundTag entity(Entity e, Level level, BlockPos min) {
        CompoundTag t = Ents.save(e, level);
        if (t == null) return null;
        relativize(t, min);
        return t;
    }

    static void relativize(CompoundTag t, BlockPos min) {
        EntityFix.shift(t, min.getX(), min.getY(), min.getZ());
        dropUuids(t);
    }

    private static void dropUuids(CompoundTag t) {
        t.remove("UUID");
        for (var p : Nbts.getListOrEmpty(t, "Passengers")) if (p instanceof CompoundTag pc) dropUuids(pc);
    }

    /** Full block-entity data (id included, x/y/z removed). */
    public static CompoundTag blockEntity(BlockEntity be, Level level) {
        CompoundTag t = be.saveWithFullMetadata(level.registryAccess());
        t.remove("x"); t.remove("y"); t.remove("z");
        return t;
    }
}
