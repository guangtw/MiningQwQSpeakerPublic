package com.example.block;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class NestedBatchAccumulatorTest {
    @Test
    public void onlyOutermostEndDrainsRecordedValues() {
        NestedBatchAccumulator<String> batch = new NestedBatchAccumulator<>();
        batch.begin();
        batch.begin();

        assertTrue(batch.record("a"));
        assertNull(batch.end());
        assertTrue(batch.isActive());
        assertEquals(List.of("a"), batch.end());
        assertFalse(batch.isActive());
    }

    @Test
    public void inactiveRecordIsRejectedAndEmptyBatchDrainsCleanly() {
        NestedBatchAccumulator<String> batch = new NestedBatchAccumulator<>();

        assertFalse(batch.record("a"));
        batch.begin();
        assertEquals(List.of(), batch.end());
        assertNull(batch.end());
    }

    @Test
    public void duplicateValuesAreRecordedOnceInInsertionOrder() {
        NestedBatchAccumulator<String> batch = new NestedBatchAccumulator<>();
        batch.begin();

        batch.record("b");
        batch.record("a");
        batch.record("b");

        assertEquals(List.of("b", "a"), batch.end());
    }
}
