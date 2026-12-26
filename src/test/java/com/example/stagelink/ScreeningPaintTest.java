package com.example.stagelink;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class ScreeningPaintTest {
    private final ScreeningPaint state=new ScreeningPaint();
    private final List<Long> delivered=new ArrayList<>();

    @Test public void paintDuringTerrainRenderingReachesAllTilesInThisFrame() {
        state.submitted(2632);
        assertTrue(state.requestRepaint());
        assertFalse(state.historyReady(delivered::add)); // world start at 2725
        state.painted(false,2726);
        state.beforeTiles(delivered::add);
        assertEquals(List.of(2726L),delivered);
        state.submitted(2750);
        state.painted(false,2751);
        state.beforeTiles(delivered::add);
        assertEquals(List.of(2726L),delivered);
        assertFalse(state.historyReady(delivered::add));
        assertTrue(state.historyReady(delivered::add));
        assertEquals(List.of(2726L,2751L),delivered);
    }

    @Test public void aLateFrameCannotReplaceAnAlreadySelectedTexture() {
        assertFalse(state.historyReady(delivered::add));
        state.submitted(12);
        state.painted(false,13);
        state.beforeTiles(delivered::add);
        assertTrue(state.historyReady(delivered::add));
        state.submitted(14);
        state.painted(false,15);
        state.beforeTiles(delivered::add);
        assertEquals(List.of(13L),delivered);
        assertFalse(state.historyReady(delivered::add));
        assertEquals(List.of(13L,15L),delivered);
    }

    @Test public void aCompletePaintBetweenTicksIsAvailableOnTheNextWorldRender() {
        state.submitted(10);
        state.painted(false,11);
        state.painted(false,17);
        assertFalse(state.requestRepaint());
        assertFalse(state.historyReady(delivered::add));
        assertEquals(List.of(11L),delivered);
        for (int i=0;i<30;i++) assertTrue(state.historyReady(delivered::add));
        assertEquals(1,delivered.size());
    }

    @Test public void aBlankPageOrPopupCannotStartHistory() {
        state.painted(false,1);
        assertFalse(state.requestRepaint());
        state.submitted(10);
        state.painted(false,9);
        state.painted(true,11);
        assertTrue(state.requestRepaint());
        assertFalse(state.requestRepaint());
        assertFalse(state.historyReady(delivered::add));
        assertTrue(delivered.isEmpty());
        state.painted(false,12);
        assertFalse(state.historyReady(delivered::add));
        assertTrue(state.historyReady(delivered::add));
        assertEquals(List.of(12L),delivered);
    }

    @Test public void anotherSubscriptionDuringUploadNeedsItsOwnLiveHandoff() {
        state.submitted(10);
        state.painted(false,12);
        assertFalse(state.historyReady(time->{
            delivered.add(time);
            state.submitted(13);
        }));
        assertFalse(state.historyReady(delivered::add));
        assertTrue(state.requestRepaint());
        state.painted(false,14);
        assertFalse(state.historyReady(delivered::add));
        assertTrue(state.historyReady(delivered::add));
        assertEquals(List.of(12L,14L),delivered);
    }

    @Test public void failedUploadCannotUnlockHistory() {
        state.submitted(Long.MAX_VALUE-2);
        state.painted(false,Long.MIN_VALUE+1);
        assertThrows(IllegalStateException.class,()->state.historyReady(time->{throw new IllegalStateException();}));
        assertFalse(state.historyReady(delivered::add));
        assertEquals(List.of(Long.MIN_VALUE+1),delivered);
    }

    @Test public void aReusedBrowserMustWaitForItsOwnPaintBeforeRecordingHistory() {
        state.submitted(8);
        state.painted(false,10);
        assertFalse(state.historyReady(delivered::add));
        assertTrue(state.historyReady(delivered::add));
        state.reset();
        state.painted(false,12);
        assertFalse(state.historyReady(delivered::add));
        assertFalse(state.requestRepaint());
        state.submitted(14);
        assertTrue(state.requestRepaint());
        state.painted(false,15);
        state.beforeTiles(delivered::add);
        assertEquals(List.of(10L,15L),delivered);
        assertTrue(state.historyReady(delivered::add));
    }
}
