package com.example.client.render.field;

import java.util.ArrayList;
import java.util.List;

/** Ranges in authored face order. Two-woofer cabinets have two separate cone runs. */
final class CabinetDriverParts {
    private enum Part { CABINET, CONE, HORN, HF_DOME, MICRO_DETAIL }
    private record Run(Part part, int start) {}
    private final List<Run> runs = new ArrayList<>();

    void mark(String name, int firstFace) {
        Part part = Part.CABINET;
        if (name.startsWith("diaphragm ") || name.startsWith("dust dome ")) part = Part.CONE;
        else if (name.equals("waveguide wall")) part = Part.HORN;
        else if (name.equals("HF dome dome") || name.equals("HF dome bond")) part = Part.HF_DOME;
        else if (name.startsWith("micro ")) part = Part.MICRO_DETAIL;
        if (runs.isEmpty() || runs.getLast().part != part) runs.add(new Run(part, firstFace));
    }

    <T> List<T> intermediate(List<T> fine, CabinetDriverParts other, List<T> coarse) {
        if (runs.size() < 2 || runs.size() != other.runs.size()) return List.of();
        List<T> result = new ArrayList<>();
        for (int i = 0; i < runs.size(); i++) {
            Part part = runs.get(i).part;
            if (part != other.runs.get(i).part) return List.of();
            boolean shell = part == Part.CABINET;
            var source = shell ? fine : coarse;
            var chosen = shell ? runs : other.runs;
            int end = i + 1 == chosen.size() ? source.size() : chosen.get(i + 1).start;
            result.addAll(source.subList(chosen.get(i).start, end));
        }
        return List.copyOf(result);
    }
}
