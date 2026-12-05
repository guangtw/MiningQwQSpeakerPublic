package com.example.screen.console;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class NeteaseQrLoginLayoutTest {
    @Test
    public void highGuiScaleKeepsQrAndButtonsSeparated() {
        NeteaseQrLoginLayout layout = NeteaseQrLoginLayout.calculate(512, 288, 320, 320);

        assertEquals(160, layout.qr().width());
        assertEquals(160, layout.qr().height());
        assertTrue(layout.qr().bottom() + 6 <= layout.statusY());
        assertTrue(layout.successY() + 10 <= layout.refreshButton().y());
        assertTrue(layout.refreshButton().bottom() <= layout.panel().bottom());
        assertTrue(layout.backButton().bottom() <= layout.panel().bottom());
    }

    @Test
    public void compactWindowBoundsEveryInteractiveElement() {
        NeteaseQrLoginLayout layout = NeteaseQrLoginLayout.calculate(320, 240, 320, 320);

        assertTrue(layout.qr().width() <= 160);
        assertTrue(layout.panel().contains(layout.qr()));
        assertTrue(layout.panel().contains(layout.refreshButton()));
        assertTrue(layout.panel().contains(layout.backButton()));
        assertTrue(layout.qr().bottom() < layout.refreshButton().y());
    }
}
