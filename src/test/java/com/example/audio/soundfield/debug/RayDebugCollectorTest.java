package com.example.audio.soundfield.debug;

import org.junit.Test;
import static org.junit.Assert.*;

public class RayDebugCollectorTest {
    @Test
    public void truncatesAtCap() {
        RayDebugCollector c = new RayDebugCollector(3);
        for (int i = 0; i < 10; i++) {
            c.addAmbient(0, 0, 0, i, 0, 0, 0, true, false);
        }
        assertEquals(3, c.size());
        RayDebugSnapshot snap = c.freeze(1, 2, 3);
        assertEquals(3, snap.segments().size());
        assertEquals(1.0, snap.earX(), 1e-9);
    }

    @Test
    public void sparseKeepsQuarterOfRays() {
        int kept = 0;
        for (int i = 0; i < 16; i++) {
            if (RayDebugCollector.shouldTraceRay(i, 16, true)) kept++;
        }
        assertEquals(4, kept);
        assertTrue(RayDebugCollector.shouldTraceRay(0, 16, false));
        assertTrue(RayDebugCollector.shouldTraceRay(7, 16, false));
    }

    @Test
    public void sparseBounceCapIsThree() {
        assertEquals(3, RayDebugCollector.maxBounceForDensity(true, 5));
        assertEquals(2, RayDebugCollector.maxBounceForDensity(true, 2));
        assertEquals(5, RayDebugCollector.maxBounceForDensity(false, 5));
    }

    @Test
    public void freezeIsImmutableCopy() {
        RayDebugCollector c = new RayDebugCollector(8);
        c.addDirect(0, 1, 0, 2, 1, 2, true);
        RayDebugSnapshot snap = c.freeze(0, 1, 0);
        assertEquals(RayDebugSegment.Kind.DIRECT, snap.segments().get(0).kind());
        assertTrue(snap.segments().get(0).occluded());
        try {
            snap.segments().add(snap.segments().get(0));
            fail("expected immutable");
        } catch (UnsupportedOperationException expected) {
            // ok
        }
    }
}
