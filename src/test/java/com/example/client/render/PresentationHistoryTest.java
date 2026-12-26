package com.example.client.render;

import org.junit.Test;
import static org.junit.Assert.*;

public class PresentationHistoryTest {
    @Test public void negativeClockStartsImmediatelyAndAdvancesNormally() {
        long start = -3_000_000_000L, period = 1_000_000_000L / 60;
        long deadline = PresentationHistory.nextDeadline(0, 0, start, period);
        assertEquals(start + period, deadline);
        assertEquals(start + period * 2, PresentationHistory.nextDeadline(start, deadline, deadline, period));
        assertEquals(1, PresentationHistory.frameAtOrBefore(new long[]{start, deadline, 0}, deadline));
    }

    @Test public void wrappedHistoryPicksTheLatestFrameBeforeTheDeadline() {
        long[] history = {160, 180, 0, 100, 120, 140};
        assertEquals(3, PresentationHistory.frameAtOrBefore(history, 60));
        assertEquals(5, PresentationHistory.frameAtOrBefore(history, 140));
        assertEquals(5, PresentationHistory.frameAtOrBefore(history, 155));
        assertEquals(0, PresentationHistory.frameAtOrBefore(history, 179));
        assertEquals(1, PresentationHistory.frameAtOrBefore(history, 999));
        assertEquals(-1, PresentationHistory.frameAtOrBefore(new long[18], 500));
    }

    @Test public void firstCopyIsUsableDuringWarmupAndNoFramesSurviveAnInterruption() {
        var h = new PresentationHistory();
        long now = 1_000_000_000L;
        assertTrue(h.due(now));
        assertEquals(-1, h.select(now, 90));
        assertTrue("failed copy may retry", h.due(now + 1));
        h.copied(now, 9, 30);
        assertFalse(h.due(now + 10_000_000L));
        assertEquals(-1, h.select(now, 34));
        assertEquals(0, h.select(now, 90));
        assertTrue(h.due(now + 500_000_001L));
        assertEquals(-1, h.select(now + 500_000_001L, 90));
        assertEquals(0, h.slot());
    }

    @Test public void maxDelayFitsAtEveryProfileWithoutRetainingUnusedSlots() {
        for (int fps : new int[]{15,30,60}) {
            int cap = PresentationHistory.capacity(fps);
            var h = new PresentationHistory();
            long now = 1_000_000_000L;
            long period = 1_000_000_000L/fps;
            for (int i = 0; i < cap*3; i++) {
                now += period;
                assertTrue(h.due(now));
                assertEquals(i % cap, h.slot());
                h.copied(now, cap, fps);
            }
            int back = (int)((220_000_000L+period-1)/period);
            assertEquals(cap - back - 1, h.select(now, 220));
            assertEquals(h.select(now, 220), h.select(now, 999));
            h.clear();
            assertEquals(-1, h.select(now, 220));
        }
    }
}
