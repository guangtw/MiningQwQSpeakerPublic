package com.example.block;

import org.junit.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class ScreenShapePlannerTest {
    @Test
    public void ringRemainsOneSparseCluster() {
        Set<ScreenShapePlanner.Cell> ring = Set.of(
                c(0, 0), c(1, 0), c(2, 0), c(0, 1),
                c(2, 1), c(0, 2), c(1, 2), c(2, 2));

        List<Set<ScreenShapePlanner.Cell>> result = ScreenShapePlanner.partition(ring, 64);

        assertEquals(1, result.size());
        assertEquals(ring, result.get(0));
        assertFalse(result.get(0).contains(c(1, 1)));
    }

    @Test
    public void lShapeRemainsOneCluster() {
        Set<ScreenShapePlanner.Cell> lShape = Set.of(
                c(0, 0), c(0, 1), c(0, 2), c(1, 0), c(2, 0));

        assertEquals(1, ScreenShapePlanner.partition(lShape, 64).size());
    }

    @Test
    public void diagonalCellsDoNotMerge() {
        assertEquals(2, ScreenShapePlanner.partition(Set.of(c(0, 0), c(1, 1)), 64).size());
    }

    @Test
    public void oversizedLineSplitsWithoutChangingMembership() {
        Set<ScreenShapePlanner.Cell> cells = new LinkedHashSet<>();
        for (int x = 0; x < 130; x++) {
            cells.add(c(x, 0));
        }

        List<Set<ScreenShapePlanner.Cell>> result = ScreenShapePlanner.partition(cells, 64);

        assertEquals(List.of(64, 64, 2), result.stream().map(Set::size).toList());
        Set<ScreenShapePlanner.Cell> flattened = new LinkedHashSet<>();
        result.forEach(flattened::addAll);
        assertEquals(cells, flattened);
    }

    private static ScreenShapePlanner.Cell c(int x, int y) {
        return new ScreenShapePlanner.Cell(x, y);
    }
}
