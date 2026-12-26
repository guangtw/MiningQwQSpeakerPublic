package com.example.client.render;

import net.minecraft.resources.Identifier;
import org.junit.Test;
import static org.junit.Assert.*;

public class StageFrameHistoryTest {
    @Test public void browserLayersReuseActiveImagesAndEvictReplacedBrowsers() {
        Identifier first = Identifier.fromNamespaceAndPath("rinku", "test_origin_0");
        var old = FieldSurfaces.display(first);
        assertSame(old, FieldSurfaces.display(first));
        for (int i = 1; i <= 32; i++)
            FieldSurfaces.display(Identifier.fromNamespaceAndPath("rinku", "test_origin_" + i));
        assertNotSame(old, FieldSurfaces.display(first));
    }
}
