package com.example.audio.soundfield.propagation;

import net.minecraft.util.math.Vec3d;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class VoxelRayWalkerTest {
    @Test
    public void axisAlignedRayVisitsEachCellInOrder() {
        List<String> cells = walk(new Vec3d(0.25, 1.25, -1.75), new Vec3d(3.75, 1.25, -1.75), 16);

        assertEquals(List.of("0,1,-2", "1,1,-2", "2,1,-2", "3,1,-2"), cells);
    }

    @Test
    public void cornerCrossingAdvancesAllTiedAxesWithoutDuplicates() {
        List<String> cells = walk(new Vec3d(0.25, 0.25, 0.25), new Vec3d(2.75, 2.75, 2.75), 16);

        assertEquals(List.of("0,0,0", "1,1,1", "2,2,2"), cells);
    }

    @Test
    public void reverseRayPreservesReverseCellOrder() {
        List<String> cells = walk(new Vec3d(3.75, 1.25, -1.75), new Vec3d(0.25, 1.25, -1.75), 16);

        assertEquals(List.of("3,1,-2", "2,1,-2", "1,1,-2", "0,1,-2"), cells);
    }

    @Test
    public void zeroLengthRayVisitsItsContainingCellOnce() {
        List<String> cells = walk(new Vec3d(-0.25, 4.5, 8.0), new Vec3d(-0.25, 4.5, 8.0), 16);

        assertEquals(List.of("-1,4,8"), cells);
    }

    @Test
    public void visitBudgetAndVisitorStopAreRespected() {
        List<String> budgeted = walk(new Vec3d(0.1, 0.1, 0.1), new Vec3d(10.1, 0.1, 0.1), 3);
        List<String> stopped = new ArrayList<>();
        int visits = VoxelRayWalker.walk(
                new Vec3d(0.1, 0.1, 0.1), new Vec3d(10.1, 0.1, 0.1), 20,
                (x, y, z) -> {
                    stopped.add(x + "," + y + "," + z);
                    return x < 1;
                });

        assertEquals(List.of("0,0,0", "1,0,0", "2,0,0"), budgeted);
        assertEquals(List.of("0,0,0", "1,0,0"), stopped);
        assertEquals(2, visits);
    }

    @Test
    public void invalidInputDoesNotInvokeVisitor() {
        List<String> cells = walk(new Vec3d(Double.NaN, 0, 0), new Vec3d(1, 0, 0), 16);
        assertEquals(List.of(), cells);
        assertEquals(0, VoxelRayWalker.walk(Vec3d.ZERO, Vec3d.ZERO, 0, (x, y, z) -> true));
        assertEquals(0, VoxelRayWalker.walk(Vec3d.ZERO, Vec3d.ZERO, 1, null));
    }

    private static List<String> walk(Vec3d from, Vec3d to, int maxCells) {
        List<String> cells = new ArrayList<>();
        VoxelRayWalker.walk(from, to, maxCells, (x, y, z) -> {
            cells.add(x + "," + y + "," + z);
            return true;
        });
        return cells;
    }
}
