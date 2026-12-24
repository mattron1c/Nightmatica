package dev.nightmatica.compat;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
//#if MC >= 12106
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
//#endif

/** Entity and block-entity data in and out of the world. */
public final class Ents {
    private Ents() {}

    /** Full entity NBT (id included) or null if it does not want to be saved. */
    public static CompoundTag save(Entity e, Level level) {
        //#if MC >= 12106
        TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
        return e.saveAsPassenger(out) ? out.buildResult() : null;
        //#else
        CompoundTag t = new CompoundTag();
        return e.saveAsPassenger(t) ? t : null;
        //#endif
    }

    public static Entity load(CompoundTag t, ServerLevel level) {
        //#if MC >= 260200
        return EntityType.loadEntityRecursive(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), t), level, net.minecraft.world.entity.EntitySpawnReason.LOAD, ent -> ent);
        //#elseif MC >= 12102
        return EntityType.loadEntityRecursive(t, level, net.minecraft.world.entity.EntitySpawnReason.LOAD, ent -> ent);
        //#else
        return EntityType.loadEntityRecursive(t, level, ent -> ent);
        //#endif
    }

    public static void load(BlockEntity be, CompoundTag t, Level level) {
        //#if MC >= 12106
        be.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, level.registryAccess(), t));
        //#else
        be.loadWithComponents(t, level.registryAccess());
        //#endif
    }
}
