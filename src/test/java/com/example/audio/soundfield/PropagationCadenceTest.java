package com.example.audio.soundfield;

import org.junit.Test;
import static org.junit.Assert.*;

public class PropagationCadenceTest {
    private final PropagationCadence cadence = new PropagationCadence();
    private static final long MS = 1_000_000;

    @Test public void stalledRenderDoesNotAccumulateAnotherTrace() {
        assertTrue(cadence.reserve(true,0,500));
        assertFalse(cadence.reserve(false,900*MS,500));
        cadence.begin(1000*MS);
        cadence.release();
        assertFalse(cadence.reserve(false,1001*MS,500));
        assertFalse(cadence.reserve(false,1499*MS,500));
        assertTrue(cadence.reserve(false,1500*MS,500));
    }

    @Test public void removalBurstAndChangesDuringATraceAreCoalesced() {
        assertTrue(cadence.reserve(false,0,500));
        cadence.begin(0);
        for (int i=0; i<32; ++i) cadence.invalidate();
        assertFalse(cadence.reserve(true,MS,500));
        cadence.release();
        assertTrue(cadence.reserve(false,MS,500));
        assertFalse(cadence.reserve(true,MS,500));
        cadence.begin(2*MS);
        cadence.release();
        assertFalse(cadence.reserve(false,3*MS,500));
    }

    @Test public void cancelledQueueDoesNotConsumeAForcedUpdateAndTheClockMayWrap() {
        assertTrue(cadence.reserve(false,Long.MAX_VALUE-100,500));
        cadence.release();
        assertTrue(cadence.reserve(false,Long.MAX_VALUE-50,500));
        cadence.begin(Long.MAX_VALUE-1);
        cadence.release();
        assertFalse(cadence.reserve(false,Long.MIN_VALUE+200*MS,500));
        assertTrue(cadence.reserve(false,Long.MIN_VALUE+500*MS,500));
    }
}
