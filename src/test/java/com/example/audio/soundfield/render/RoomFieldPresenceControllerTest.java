package com.example.audio.soundfield.render;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class RoomFieldPresenceControllerTest {

    @Test
    public void weakExistingTailRisesSlowlyAndStopsAtChannelBound() {
        RoomFieldPresenceController controller = new RoomFieldPresenceController();
        float gain = 1f;
        for (int i = 0; i < 80; i++) {
            gain = controller.update(1f, 0.01f, 0.30f, 1024, 48_000f);
        }
        assertTrue("gain=" + gain, gain > 2.95f);
        assertTrue("gain=" + gain, gain <= 3f);
    }

    @Test
    public void adequateTailIsNeverAttenuated() {
        RoomFieldPresenceController controller = new RoomFieldPresenceController();
        assertEquals(1f, controller.update(1f, 0.5f, 0.22f, 1024, 48_000f), 1e-6f);
    }

    @Test
    public void oneStrongDirectBlockCannotPumpAnOtherwiseBalancedTail() {
        RoomFieldPresenceController controller = new RoomFieldPresenceController();
        for (int i = 0; i < 80; i++) {
            controller.update(0.20f, 0.045f, 0.22f, 1024, 48_000f);
        }
        float before = controller.gain();
        float after = controller.update(1f, 0.045f, 0.22f, 1024, 48_000f);

        assertTrue("before=" + before, before <= 1.01f);
        assertTrue("after=" + after, after <= 1.02f);
    }

    @Test
    public void silenceCannotCreateMakeupAndReleaseReturnsToUnity() {
        RoomFieldPresenceController controller = new RoomFieldPresenceController();
        assertEquals(1f, controller.update(1f, 0f, 0.30f, 1024, 48_000f), 1e-6f);

        for (int i = 0; i < 80; i++) {
            controller.update(1f, 0.01f, 0.30f, 1024, 48_000f);
        }

        float gain = 3f;
        for (int i = 0; i < 260; i++) {
            gain = controller.update(1f, 0.5f, 0.22f, 1024, 48_000f);
        }
        assertTrue("released gain=" + gain, gain < 1.03f);
    }
}
