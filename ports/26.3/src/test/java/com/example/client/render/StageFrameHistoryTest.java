package com.example.client.render;

import net.minecraft.resources.Identifier;
import org.junit.Test;
import static org.junit.Assert.*;

public class StageFrameHistoryTest {
    @Test public void wrappedHistoryPicksTheLatestFrameBeforeTheDeadline() {
        long[] history = {160, 180, 0, 100, 120, 140};
        assertEquals(3, StagePresentationDelay.frameAtOrBefore(history, 60));
        assertEquals(5, StagePresentationDelay.frameAtOrBefore(history, 140));
        assertEquals(5, StagePresentationDelay.frameAtOrBefore(history, 155));
        assertEquals(0, StagePresentationDelay.frameAtOrBefore(history, 179));
        assertEquals(1, StagePresentationDelay.frameAtOrBefore(history, 999));
        assertEquals(-1, StagePresentationDelay.frameAtOrBefore(new long[18], 500));
    }

    @Test public void browserLayersReuseActiveImagesAndEvictReplacedBrowsers() {
        Identifier first = Identifier.fromNamespaceAndPath("rinku", "test_origin_0");
        var old = FieldSurfaces.display(first);
        assertSame(old, FieldSurfaces.display(first));
        for (int i = 1; i <= 32; i++)
            FieldSurfaces.display(Identifier.fromNamespaceAndPath("rinku", "test_origin_" + i));
        assertNotSame(old, FieldSurfaces.display(first));
    }
}
