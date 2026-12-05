package com.example.block;

import net.minecraft.block.Block;
import net.minecraft.util.math.Direction;
import net.minecraft.util.shape.VoxelShape;

/**
 * Helpers for horizontal-facing blocks whose base shape is authored facing NORTH
 * (front / grille / screen on the north face, -Z).
 */
public final class HorizontalFacingShapes {
    private HorizontalFacingShapes() {
    }

    /**
     * Rotate a NORTH-authored axis-aligned cuboid shape to the given horizontal facing.
     * Coordinates are in pixel units (0..16), same as {@link Block#createCuboidShape}.
     */
    public static VoxelShape cuboidFacingNorth(double minX, double minY, double minZ, double maxX, double maxY,
            double maxZ, Direction facing) {
        return switch (facing) {
            case SOUTH -> Block.createCuboidShape(16 - maxX, minY, 16 - maxZ, 16 - minX, maxY, 16 - minZ);
            case WEST -> Block.createCuboidShape(minZ, minY, 16 - maxX, maxZ, maxY, 16 - minX);
            case EAST -> Block.createCuboidShape(16 - maxZ, minY, minX, 16 - minZ, maxY, maxX);
            default -> Block.createCuboidShape(minX, minY, minZ, maxX, maxY, maxZ); // NORTH
        };
    }
}
