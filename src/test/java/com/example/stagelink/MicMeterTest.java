package com.example.stagelink;

import org.junit.Test;

import static org.junit.Assert.*;

public class MicMeterTest {
    @Test public void connectedSilenceIsDifferentFromDisconnectedAndMute() {
        int gains = MicMeter.UNITY ^ (100 << 7);
        int inputs = 51 | 101 << 7 | 1 << 14;
        long packet = MicMeter.pack(gains, inputs);
        assertEquals(0, packet >>> 56);
        MicMeter display = MicMeter.unpack(packet, 80);
        assertEquals(gains, display.gains());
        assertEquals(inputs, display.inputs());
        assertTrue(display.connected(2));
        assertFalse(display.connected(3));
        assertEquals(0, display.level(2));
        assertEquals(100, display.level(1));
        assertEquals(0, display.gain(1));
        assertEquals(50, display.bus(false));
        assertEquals(40, display.bus(true));
    }

    @Test public void displaySettlesBeforeNextSampleAndExpiresWithoutRestoringGain() {
        var target = new MicMeter(MicMeter.UNITY & ~127, 101, 75);
        var motion = new MicMeter.Motion(MicMeter.IDLE, target, 0);
        assertEquals(100, motion.at(0).gain(0));
        assertEquals(50, motion.at(62_500_000).gain(0));
        assertEquals(100, motion.at(62_500_000).level(0));
        assertEquals(target, motion.at(250_000_000));
        assertEquals(50, motion.at(600_000_000).level(0));
        assertEquals(new MicMeter(target.gains(), 0, 75), motion.at(900_000_000));
    }

    @Test public void malformedMeterCannotOverrunAStrip() {
        var state = MicMeter.unpack(-1, 1000);
        assertEquals(100, state.bus(true));
        for (int k=0; k<4; k++) {
            assertEquals(100, state.level(k));
            assertEquals(100, state.gain(k));
        }
    }
}
