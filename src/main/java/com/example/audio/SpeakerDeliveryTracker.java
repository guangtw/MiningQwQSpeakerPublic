package com.example.audio;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Server-thread state for one player. Positions alone cannot identify a voice across worlds or sessions. */
public final class SpeakerDeliveryTracker<D, P> {
    private record Voice<P>(P console, long epoch) {}

    private D dimension;
    private final Map<P, Voice<P>> delivered = new HashMap<>();

    public List<P> enterDimension(D current) {
        if (Objects.equals(dimension, current)) return List.of();
        dimension = current;
        List<P> old = List.copyOf(delivered.keySet());
        delivered.clear();
        return old;
    }

    public boolean hasVoice(P speaker, P console, long epoch) {
        Voice<P> voice = delivered.get(speaker);
        return voice != null && voice.epoch() == epoch && voice.console().equals(console);
    }

    public boolean hasConsole(P console, long epoch) {
        for (Voice<P> voice : delivered.values()) {
            if (voice.epoch() == epoch && voice.console().equals(console)) return true;
        }
        return false;
    }

    public void record(P speaker, P console, long epoch) {
        delivered.put(speaker, new Voice<>(console, epoch));
    }

    public boolean forget(P speaker) {
        return delivered.remove(speaker) != null;
    }

    public List<P> removeAbsent(Set<P> visibleSpeakers) {
        List<P> removed = new ArrayList<>();
        var iter = delivered.keySet().iterator();
        while (iter.hasNext()) {
            P speaker = iter.next();
            if (!visibleSpeakers.contains(speaker)) {
                removed.add(speaker);
                iter.remove();
            }
        }
        return removed;
    }
}
