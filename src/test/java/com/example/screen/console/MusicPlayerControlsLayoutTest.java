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
        assertEquals(12, controls.progress().height());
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
    public void controlsStayDisjointAtEveryGuiScale() {
        for (int w=320;w<910;w++) {
            var layout=MusicConsoleLayout.calculate(w,300,true);
            var c=MusicPlayerControlsLayout.calculate(0,layout.playerTop(),layout.windowWidth(),
                    layout.playerBarHeight(),layout.compact());
            var rects=java.util.List.of(c.favorite(),c.previous(),c.playPause(),c.next(),c.mode(),c.volume(),c.queue(),c.progress());
            for (var a:rects) {
                assertTrue(a.x()>=0 && a.right()<=layout.windowWidth());
                assertFalse(a.contains(a.right(),a.centerY()));
                for (var b:rects) if (a!=b) assertFalse(a.intersects(b));
            }
        }
    }

    @Test
    public void queueButtonContainsItsVisibleCenter() {
        var controls = MusicPlayerControlsLayout.calculate(10, 360, 720, 60, false);
        assertTrue(controls.queue().contains(controls.queue().centerX(), controls.queue().centerY()));
    }
}
