package com.example.block;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;

public class ScreenClusterGeometryTest {
    @Test
    public void actualOriginCellResolvesVirtualCanvasBase() {
        BlockPos actualOrigin = new BlockPos(10, 20, 30);

        assertEquals(new BlockPos(12, 20, 30),
                ScreenClusterRegistry.computeCanvasBase(actualOrigin, Direction.NORTH, 2, 0));
    }

    @Test
    public void canvasBaseRoundTripsForEveryHorizontalFacing() {
        BlockPos actualOrigin = new BlockPos(10, 20, 30);

        for (Direction facing : List.of(
                Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST)) {
            BlockPos base = ScreenClusterRegistry.computeCanvasBase(actualOrigin, facing, 2, 3);

            assertEquals(actualOrigin,
                    ScreenClusterRegistry.computeMemberPos(base, facing, 2, 3));
        }
    }

    @Test
    public void hitCellKeepsTheActualOriginsCanvasOffset() {
        assertEquals(3, ScreenClusterRegistry.computeCellXFromOffset(Direction.NORTH, 2, -1, 0));
        assertEquals(3, ScreenClusterRegistry.computeCellXFromOffset(Direction.SOUTH, 2, 1, 0));
        assertEquals(3, ScreenClusterRegistry.computeCellXFromOffset(Direction.WEST, 2, 0, 1));
        assertEquals(3, ScreenClusterRegistry.computeCellXFromOffset(Direction.EAST, 2, 0, -1));
    }
}
