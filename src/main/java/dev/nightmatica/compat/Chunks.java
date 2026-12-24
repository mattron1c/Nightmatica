package dev.nightmatica.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.function.Consumer;

/** Singleplayer world access: loading many chunks at once and the small side effects of writing blocks. */
public final class Chunks {
    private Chunks() {}

    /** Runs a task on the server thread after the current one, letting the game tick in between. */
    public static void later(ServerLevel level, Runnable r) {
        ForkJoinPool.commonPool().execute(() -> level.getServer().execute(r));
    }

    /**
     * Loads (or generates) a chunk without blocking anyone, keeps it loaded for a few seconds and hands it
     * over on the server thread. The future completes after {@code use} did, or with its error.
     */
    public static CompletableFuture<Void> load(ServerLevel level, int cx, int cz, Consumer<LevelChunk> use) {
        return CompletableFuture.runAsync(() -> hold(level, cx, cz), level.getServer())
                .thenComposeAsync(v -> level.getChunkSource().getChunkFuture(cx, cz, ChunkStatus.FULL, true), ForkJoinPool.commonPool())
                .thenAcceptAsync(r -> use.accept(r.orElse(null) instanceof LevelChunk c ? c
                        : (LevelChunk) level.getChunk(cx, cz, ChunkStatus.FULL, true)), level.getServer());
    }

    private static void hold(ServerLevel level, int cx, int cz) {
        // the portal ticket is the vanilla one that lasts long enough (15 s) to generate terrain under load
        //#if MC >= 12105
        level.getChunkSource().addTicketWithRadius(TicketType.PORTAL, new ChunkPos(cx, cz), 0);
        //#else
        level.getChunkSource().addRegionTicket(TicketType.PORTAL, new ChunkPos(cx, cz), 0, new BlockPos(cx << 4, 0, cz << 4));
        //#endif
    }

    public static boolean entitiesLoaded(ServerLevel level, LevelChunk c) {
        //#if MC >= 260100
        return level.areEntitiesLoaded(c.getPos().pack());
        //#else
        return level.areEntitiesLoaded(c.getPos().toLong());
        //#endif
    }

    public static boolean lightDiffers(LevelChunk c, BlockPos p, BlockState a, BlockState b) {
        //#if MC >= 12102
        return LightEngine.hasDifferentLightProperties(a, b);
        //#else
        return LightEngine.hasDifferentLightProperties(c, p, a, b);
        //#endif
    }

    /** A full cube that neither lets light through nor gives any off. */
    public static boolean solid(BlockState s) {
        //#if MC >= 12102
        return s.getLightEmission() == 0 && s.isSolidRender();
        //#else
        return s.getLightEmission() == 0 && s.isSolidRender(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
        //#endif
    }

    public static boolean hasPoi(BlockState s) { return PoiTypes.hasPoi(s); }

    /** Keeps villager beds, job sites, portals and the like findable. */
    public static void poi(ServerLevel level, BlockPos p, BlockState a, BlockState b) {
        if (!PoiTypes.hasPoi(a) && !PoiTypes.hasPoi(b)) return;
        //#if MC >= 12105
        level.updatePOIOnBlockStateChange(p.immutable(), a, b);
        //#else
        level.onBlockStateChange(p.immutable(), a, b);
        //#endif
    }
}
