package com.example.block;

import com.example.MiningQwQMod;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Server-thread batch lifetime for optional bulk-placement integrations. */
public final class WebScreenBatchCoordinator {
    private static final ThreadLocal<NestedBatchAccumulator<PlacedScreen>> CURRENT = new ThreadLocal<>();

    // /fill and /setblock skip onPlaced. Collect their seeds once per server tick.
    // A normal item placement consumes its seed immediately in record().
    private static final ThreadLocal<Map<ServerWorld, Set<BlockPos>>> ADDED = new ThreadLocal<>();

    static void added(ServerWorld world, BlockPos pos) {
        var pending = ADDED.get();
        if (pending == null) {
            pending = new LinkedHashMap<>();
            ADDED.set(pending);
        }
        pending.computeIfAbsent(world, ignored -> new LinkedHashSet<>()).add(pos.toImmutable());
    }

    public static void reset() {
        ADDED.remove();
        CURRENT.remove();
    }

    private WebScreenBatchCoordinator() {
    }

    /** Bulk placements are synchronous. A batch left open at end of tick belongs to a failed caller. */
    public static void finishAbandonedBatch() {
        NestedBatchAccumulator<PlacedScreen> batch = CURRENT.get();
        CURRENT.remove();
        var pending = ADDED.get();
        ADDED.remove();
        if (pending != null) pending.forEach((world, seeds) -> {
            if (!seeds.isEmpty()) ScreenClusterRegistry.rebuildClustersFromSeeds(world, seeds, null);
        });
        if (batch == null || !batch.isActive()) return;
        List<PlacedScreen> placed;
        do { placed = batch.end(); } while (placed == null);
        flushByWorld(placed);
    }

    public static void beginBatch() {
        NestedBatchAccumulator<PlacedScreen> batch = CURRENT.get();
        if (batch == null) {
            batch = new NestedBatchAccumulator<>();
            CURRENT.set(batch);
        }
        batch.begin();
    }

    public static boolean record(ServerWorld world, BlockPos pos, @Nullable PlayerEntity player) {
        NestedBatchAccumulator<PlacedScreen> batch = CURRENT.get();
        var pending = ADDED.get();
        if (pending != null) {
            var seeds = pending.get(world);
            if (seeds != null) seeds.remove(pos);
        }
        return batch != null
                && world != null
                && pos != null
                && batch.record(new PlacedScreen(world, pos.toImmutable(), player));
    }

    public static void endBatch() {
        NestedBatchAccumulator<PlacedScreen> batch = CURRENT.get();
        if (batch == null) {
            return;
        }
        List<PlacedScreen> placed = batch.end();
        if (placed == null) {
            return;
        }

        CURRENT.remove();
        flushByWorld(placed);
    }

    private static void flushByWorld(List<PlacedScreen> placed) {
        Map<ServerWorld, WorldBatch> batches = new LinkedHashMap<>();
        for (PlacedScreen screen : placed) {
            WorldBatch worldBatch = batches.computeIfAbsent(screen.world(), ignored -> new WorldBatch());
            worldBatch.positions.add(screen.pos());
            if (worldBatch.notifyPlayer == null && screen.player() != null) {
                worldBatch.notifyPlayer = screen.player();
            }
        }

        for (Map.Entry<ServerWorld, WorldBatch> entry : batches.entrySet()) {
            try {
                ScreenClusterRegistry.rebuildClustersFromSeeds(
                        entry.getKey(), entry.getValue().positions, entry.getValue().notifyPlayer);
            } catch (Throwable error) {
                MiningQwQMod.LOGGER.error("[WebScreen] Failed to rebuild a completed placement batch ({})", error.getClass().getSimpleName());
            }
        }
    }

    private record PlacedScreen(ServerWorld world, BlockPos pos, @Nullable PlayerEntity player) {
    }

    private static final class WorldBatch {
        private final Set<BlockPos> positions = new LinkedHashSet<>();
        private PlayerEntity notifyPlayer;
    }
}
