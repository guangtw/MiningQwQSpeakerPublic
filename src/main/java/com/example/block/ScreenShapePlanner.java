package com.example.block;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Pure deterministic planning for sparse, irregular screen canvases. */
public final class ScreenShapePlanner {
    private ScreenShapePlanner() {
    }

    public record Cell(int x, int y) implements Comparable<Cell> {
        @Override
        public int compareTo(Cell other) {
            int byY = Integer.compare(y, other.y);
            return byY != 0 ? byY : Integer.compare(x, other.x);
        }
    }

    private record Tile(int x, int y) implements Comparable<Tile> {
        @Override
        public int compareTo(Tile other) {
            int byY = Integer.compare(y, other.y);
            return byY != 0 ? byY : Integer.compare(x, other.x);
        }
    }

    public static List<Set<Cell>> partition(Set<Cell> input, int maxSpan) {
        if (input == null || input.isEmpty()) {
            return List.of();
        }
        if (maxSpan < 1) {
            throw new IllegalArgumentException("maxSpan must be positive");
        }

        List<Set<Cell>> result = new ArrayList<>();
        for (Set<Cell> component : connectedComponents(input)) {
            int minX = component.stream().mapToInt(Cell::x).min().orElseThrow();
            int minY = component.stream().mapToInt(Cell::y).min().orElseThrow();
            Map<Tile, Set<Cell>> tiles = new TreeMap<>();
            for (Cell cell : component) {
                Tile tile = new Tile(
                        Math.floorDiv(cell.x() - minX, maxSpan),
                        Math.floorDiv(cell.y() - minY, maxSpan));
                tiles.computeIfAbsent(tile, ignored -> new TreeSet<>()).add(cell);
            }
            for (Set<Cell> tileCells : tiles.values()) {
                result.addAll(connectedComponents(tileCells));
            }
        }

        result.sort(Comparator.comparing(ScreenShapePlanner::firstCell));
        return List.copyOf(result);
    }

    private static List<Set<Cell>> connectedComponents(Set<Cell> input) {
        TreeSet<Cell> remaining = new TreeSet<>(input);
        List<Set<Cell>> result = new ArrayList<>();
        while (!remaining.isEmpty()) {
            Cell seed = remaining.pollFirst();
            LinkedHashSet<Cell> component = new LinkedHashSet<>();
            Deque<Cell> queue = new ArrayDeque<>();
            component.add(seed);
            queue.add(seed);

            while (!queue.isEmpty()) {
                Cell current = queue.removeFirst();
                for (Cell neighbor : neighbors(current)) {
                    if (remaining.remove(neighbor)) {
                        component.add(neighbor);
                        queue.addLast(neighbor);
                    }
                }
            }
            result.add(Collections.unmodifiableSet(component));
        }
        return result;
    }

    private static List<Cell> neighbors(Cell cell) {
        return List.of(
                new Cell(cell.x(), cell.y() - 1),
                new Cell(cell.x() - 1, cell.y()),
                new Cell(cell.x() + 1, cell.y()),
                new Cell(cell.x(), cell.y() + 1));
    }

    private static Cell firstCell(Set<Cell> cells) {
        return cells.stream().min(Cell::compareTo).orElseThrow();
    }
}
