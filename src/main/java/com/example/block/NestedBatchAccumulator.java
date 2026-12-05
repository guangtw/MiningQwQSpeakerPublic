package com.example.block;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class NestedBatchAccumulator<T> {
    private int depth;
    private final Set<T> values = new LinkedHashSet<>();

    void begin() {
        depth++;
    }

    boolean record(T value) {
        if (!isActive()) {
            return false;
        }
        values.add(value);
        return true;
    }

    List<T> end() {
        if (!isActive()) {
            return null;
        }
        depth--;
        if (isActive()) {
            return null;
        }
        List<T> drained = List.copyOf(values);
        values.clear();
        return drained;
    }

    boolean isActive() {
        return depth > 0;
    }
}
