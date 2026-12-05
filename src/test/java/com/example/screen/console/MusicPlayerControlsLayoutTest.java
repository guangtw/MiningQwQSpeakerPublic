package com.example.screen.console;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MusicPlayerControlsLayoutTest {
    @Test
    public void normalControlsHaveDistinctHitTargets() {
        var controls = MusicPlayerControlsLayout.calculate(10, 360, 720, 60, false);
        assertFalse(controls.favorite().intersects(controls.previous()));
        assertFalse(controls.previous().intersects(controls.playPause()));
        assertFalse(controls.playPause().intersects(controls.next()));
        assertFalse(controls.next().intersects(controls.queue()));
        assertEquals(4, controls.progress().height());
    }

    @Test
    public void compactControlsStayInsideWindowAndDoNotOverlap() {
        var controls = MusicPlayerControlsLayout.calculate(0, 208, 400, 52, true);
        assertTrue(controls.favorite().x() >= 0);
        assertTrue(controls.queue().right() <= 400);
        assertFalse(controls.favorite().intersects(controls.previous()));
        assertFalse(controls.next().intersects(controls.queue()));
    }

    @Test
    public void queueButtonContainsItsVisibleCenter() {
        var controls = MusicPlayerControlsLayout.calculate(10, 360, 720, 60, false);
        assertTrue(controls.queue().contains(controls.queue().centerX(), controls.queue().centerY()));
    }
}
