package com.example.stagelink;

import com.example.block.LightCue;
import org.junit.Test;
import static org.junit.Assert.*;

public class MicSpotlightTest {
    @Test public void sustainedChallengerWinsButBackbeatsAndPausesDoNotStealTheLight() {
        var spot=new MicSpotlight();
        assertEquals(-1,spot.choose(4,2,0));
        assertEquals(4,spot.choose(4,50,0));
        assertEquals(4,spot.choose(2,84,50));
        assertEquals(4,spot.choose(4,61,61));
        assertEquals(4,spot.choose(2,70,60));
        assertEquals(4,spot.choose(2,73,60));
        assertEquals(4,spot.choose(2,88,52));
        assertEquals(2,spot.choose(2,86,50));
        for(int i=0;i<3;i++) assertEquals(2,spot.choose(-1,0,0));
        assertEquals(-1,spot.choose(-1,0,0));
    }

    @Test public void voiceSourceAndPerformerSurviveScenePacking() {
        var live=LightCue.DEFAULT.edit(LightCue.Edit.BAND,5).edit(LightCue.Edit.AIM,LightCue.PERFORMER);
        var copy=LightCue.unpack(live.pack(),live.sequence()).withShow(live.show());
        assertEquals(live,copy);
        assertTrue(live.follows());
        assertFalse(live.chasing());
        assertEquals(LightCue.PERFORMER,live.aim());
        assertEquals(0,live.edit(LightCue.Edit.AIM,LightCue.PERFORMER+1).aim());
        assertEquals(0,live.edit(LightCue.Edit.ROTATE,0).aim());
    }
}
