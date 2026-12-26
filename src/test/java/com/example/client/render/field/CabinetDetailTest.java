package com.example.client.render.field;

import org.junit.Test;
import static org.junit.Assert.*;
import static com.example.client.render.field.CabinetDetail.*;
import java.util.List;

public class CabinetDetailTest {
    @Test public void resolutionAndZoomPreserveVisibleDetail() {
        // Focal lengths for 480p and 1080p at approximately 70 degrees vertical FOV.
        assertEquals(FAR, select(343, 6, null));
        assertEquals(MIDDLE, select(771, 6, null));
        assertEquals(FULL, select(1542, 6, null));
        assertEquals(FULL, select(5200, 25, FAR));
        assertEquals(FULL, select(120, 2, FAR));
        assertEquals(FAR, select(771, 32, FULL));
    }

    @Test public void smallCameraMovementsRetainThePreviousMesh() {
        assertEquals(MIDDLE, select(680, 10, MIDDLE));
        assertEquals(FAR, select(680, 10, FAR));
        assertEquals(MIDDLE, select(800, 10, FAR));
        assertEquals(FAR, select(590, 10, FULL));
        assertEquals(MIDDLE, select(1580, 10, MIDDLE));
        assertEquals(FULL, select(1580, 10, FULL));
        assertEquals(FULL, select(360, 3.05, FULL));
        assertEquals(MIDDLE, select(360, 3.05, MIDDLE));
    }

    @Test public void liveInputMeshesUseTheSameCacheAndKeepFineMarkings() {
        for (var name : List.of("stage_microphone", "mic_stand", "mic_receiver", "mic_mixer")) {
            assertTrue(CabinetDetail.hasDetailLevels("block/" + name));
            assertTrue(CabinetDetail.hasDetailLevels("far/block/" + name));
        }
        assertFalse(CabinetDetail.hasDetailLevels("block/music_console"));
        var near = new CabinetDriverParts();
        var far = new CabinetDriverParts();
        near.mark("fader well", 0);
        near.mark("micro encoder", 1);
        near.mark("raised designation", 4);
        far.mark("fader well", 0);
        far.mark("micro encoder", 1);
        far.mark("raised designation", 2);
        assertEquals(List.of(1, 7, 5), near.intermediate(List.of(1, 2, 3, 4, 5), far, List.of(6, 7, 8)));
    }

    @Test public void matchingDriverRunsKeepTheFineMountAndFaceOrder() {
        var fine = new CabinetDriverParts();
        var far = new CabinetDriverParts();
        fine.mark("shell", 0); fine.mark("diaphragm roll", 1); fine.mark("mount", 3);
        far.mark("shell", 0); far.mark("diaphragm roll", 1); far.mark("mount", 2);
        assertEquals(List.of(10, 21, 13), fine.intermediate(List.of(10, 11, 12, 13), far, List.of(20, 21, 22)));
        far.mark("waveguide wall", 3);
        assertTrue(fine.intermediate(List.of(10, 11, 12, 13), far, List.of(20, 21, 22, 23)).isEmpty());
    }
}
