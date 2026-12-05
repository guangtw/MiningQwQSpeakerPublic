package com.example.compat;

import org.junit.Test;

public class EffortlessBuildingBatchApiTest {
    @Test
    public void nestedEmptyBatchCanOpenAndCloseWithoutLeaking() {
        EffortlessBuildingBatchApi.beginBatch();
        EffortlessBuildingBatchApi.beginBatch();
        EffortlessBuildingBatchApi.endBatch();
        EffortlessBuildingBatchApi.endBatch();
        EffortlessBuildingBatchApi.endBatch();
    }
}
