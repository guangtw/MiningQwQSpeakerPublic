package com.example.compat;

import com.example.block.WebScreenBatchCoordinator;

/** Stable no-Minecraft-signature API discovered reflectively by Effortless Building. */
public final class EffortlessBuildingBatchApi {
    private EffortlessBuildingBatchApi() {
    }

    public static void beginBatch() {
        WebScreenBatchCoordinator.beginBatch();
    }

    public static void endBatch() {
        WebScreenBatchCoordinator.endBatch();
    }
}
