package com.example.screen.console;

import org.junit.Test;

import static org.junit.Assert.*;

public class MusicConsoleLayoutTest {
    @Test
    public void largeWindowKeepsPlayerVisibleAndAllowsQueueDrawer() {
        MusicConsoleLayout layout = MusicConsoleLayout.calculate(900, 600, true);

        assertEquals(720, layout.windowWidth());
        assertEquals(420, layout.windowHeight());
        assertTrue(layout.playerBarHeight() >= 52);
        assertTrue(layout.queueDrawerWidth() >= 190);
        assertTrue(layout.contentBottom() <= layout.playerTop() - 6);
    }

    @Test
    public void compactWindowKeepsOverlayAndFullWidthContent() {
        MusicConsoleLayout layout = MusicConsoleLayout.calculate(560, 340, true);

        assertTrue(layout.compact());
        assertTrue(layout.headerHeight() <= 40);
        assertTrue(layout.queueDrawerWidth() >= 190);
        assertTrue(layout.windowWidth() <= 560);
    }
}
