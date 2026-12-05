package com.example.audio;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class StageWebGestureGateTest {

    @Test
    public void autoplayWithoutGestureIsNotAuthorized() {
        AtomicLong now = new AtomicLong(10_000L);
        StageWebGestureGate gate = new StageWebGestureGate(now::get, 3_000L);

        assertFalse(gate.canStartStageAudio());
    }

    @Test
    public void gestureAuthorizesOnlyThreeSecondWindow() {
        AtomicLong now = new AtomicLong(10_000L);
        StageWebGestureGate gate = new StageWebGestureGate(now::get, 3_000L);
        gate.recordGesture();

        now.set(12_999L);
        assertTrue(gate.canStartStageAudio());

        now.set(13_001L);
        assertFalse(gate.canStartStageAudio());
    }

    @Test
    public void authorizationIsConsumedByOneStageStart() {
        AtomicLong now = new AtomicLong(10_000L);
        StageWebGestureGate gate = new StageWebGestureGate(now::get, 3_000L);
        gate.recordGesture();

        assertTrue(gate.consumeForStageStart());
        assertFalse(gate.consumeForStageStart());
    }

    @Test
    public void clearRevokesPendingAuthorization() {
        AtomicLong now = new AtomicLong(10_000L);
        StageWebGestureGate gate = new StageWebGestureGate(now::get, 3_000L);
        gate.recordGesture();

        gate.clear();

        assertFalse(gate.canStartStageAudio());
    }
}
