package com.example.util;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Read-only world lookup that never requests generation or completion of a chunk future.
 */
public final class LoadedWorldAccess {
    private LoadedWorldAccess() {
    }

    public static WorldChunk getChunk(World world, int chunkX, int chunkZ) {
        if (world == null) {
            return null;
        }
        if (world instanceof ServerWorld serverWorld) {
            return serverWorld.getChunkManager().getWorldChunk(chunkX, chunkZ);
        }
        Chunk chunk = world.getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
        return chunk instanceof WorldChunk worldChunk ? worldChunk : null;
    }

    public static BlockEntity getBlockEntity(World world, BlockPos pos) {
        if (world == null || pos == null) {
            return null;
        }
        WorldChunk chunk = getChunk(world, pos.getX() >> 4, pos.getZ() >> 4);
        return chunk != null ? chunk.getBlockEntity(pos) : null;
    }

    public static <T extends BlockEntity> T getBlockEntity(World world, BlockPos pos, Class<T> type) {
        BlockEntity blockEntity = getBlockEntity(world, pos);
        return type.isInstance(blockEntity) ? type.cast(blockEntity) : null;
    }
}
