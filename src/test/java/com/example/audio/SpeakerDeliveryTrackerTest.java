package com.example.audio;

import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public class SpeakerDeliveryTrackerTest {
    @Test
    public void crossingOneBoundaryOnlyAddsOrStopsThatVoice() {
        var first = new SpeakerDeliveryTracker<String, Integer>();
        var other = new SpeakerDeliveryTracker<String, Integer>();
        first.enterDimension("overworld");
        other.enterDimension("overworld");
        first.record(10, 1000, 7);
        other.record(10, 1000, 7);
        assertFalse(first.hasVoice(20, 1000, 7));
        assertTrue(first.hasConsole(1000, 7));
        assertFalse(first.hasConsole(1000, 8));
        first.record(20, 1000, 7);
        assertTrue(first.hasVoice(10, 1000, 7));
        assertTrue(first.hasVoice(20, 1000, 7));
        assertEquals(List.of(10), first.removeAbsent(Set.of(20)));
        assertEquals(List.of(), first.removeAbsent(Set.of(20)));
        assertFalse(first.hasVoice(10, 1000, 7));
        assertTrue(other.hasVoice(10, 1000, 7));
    }

    @Test
    public void teleportToIdenticalCoordinatesInAnotherWorldStopsOldVoicesBeforeReplay() {
        var tracker = new SpeakerDeliveryTracker<String, Integer>();
        tracker.enterDimension("overworld");
        tracker.record(10, 1000, 7);
        assertEquals(List.of(), tracker.enterDimension("overworld"));
        assertEquals(List.of(10), tracker.enterDimension("nether"));
        assertFalse(tracker.hasVoice(10, 1000, 7));
        tracker.record(10, 1000, 7);
        assertTrue(tracker.hasVoice(10, 1000, 7));
        assertEquals(List.of(10), tracker.removeAbsent(Set.of()));
    }

    @Test
    public void pauseTrackChangeAndNewConsoleAtSameSpeakerAreSeparateDeliveries() {
        var tracker = new SpeakerDeliveryTracker<String, Integer>();
        tracker.enterDimension("overworld");
        tracker.record(4, 8, 5);
        assertFalse(tracker.hasVoice(4, 8, 6));
        assertFalse(tracker.hasVoice(4, 9, 5));
        assertTrue(tracker.forget(4));
        assertFalse(tracker.forget(4));
        assertFalse(tracker.hasVoice(4, 8, 5));
        tracker.record(4, 9, 6);
        assertTrue(tracker.hasVoice(4, 9, 6));
    }
}
