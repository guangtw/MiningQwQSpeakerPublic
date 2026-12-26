package com.example.block;

import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.util.math.BlockPos;

/** Renderer anchor only. No tick, inventory, capture state or device data is stored here. */
public final class MicUnitEntity extends BlockEntity {
    public MicUnitEntity(BlockPos pos, BlockState state) {
        super(ModBlocks.MIC_UNIT_ENTITY, pos, state);
    }
}
