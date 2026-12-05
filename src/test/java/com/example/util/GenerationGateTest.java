package com.example.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class GenerationGateTest {
    @Test
    public void invalidationRejectsPreviouslyCapturedAsyncWork() throws Exception {
        Class<?> type;
        try {
            type = Class.forName("com.example.util.GenerationGate");
        } catch (ClassNotFoundException missing) {
            fail("GenerationGate is required to invalidate stale async BlockEntity callbacks");
            return;
        }

        Object gate = type.getConstructor().newInstance();
        long initial = (long) type.getMethod("capture").invoke(gate);
        assertTrue((boolean) type.getMethod("isCurrent", long.class).invoke(gate, initial));

        long next = (long) type.getMethod("advance").invoke(gate);
        assertEquals(initial + 1L, next);
        assertFalse((boolean) type.getMethod("isCurrent", long.class).invoke(gate, initial));
        assertTrue((boolean) type.getMethod("isCurrent", long.class).invoke(gate, next));
    }
}
