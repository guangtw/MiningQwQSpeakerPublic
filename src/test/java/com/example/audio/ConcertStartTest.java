package com.example.audio;

import net.minecraft.util.math.BlockPos;
import org.junit.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class ConcertStartTest {
    @Test public void preparationUsesExistingLeadAndPreservesTheFirstSample() {
        for (int network : new int[]{0, 12, 160, 400}) {
            var start = ConcertStart.fromServer(12000, 12000, 10000, 9000 + network, network, null);
            assertEquals(11000, start.cueMs());
            assertEquals(11000, start.originMs());
            assertEquals(0, start.contentMs());
        }
    }

    @Test public void measuredClockPreservesTheSeekPositionEvenWhenAPacketIsLate() {
        var first = ConcertStart.fromServer(95000, 20000, 94500, 96000, 0, 175L);
        var later = ConcertStart.fromServer(95000, 20000, 94000, 99000, 400, 175L);
        assertEquals(first, later);
        assertEquals(95175, first.cueMs());
        assertEquals(75000, first.contentMs());
    }

    @Test public void missingOriginsAndInvalidTimesCannotBecomeUnboundedSeeks() {
        assertEquals(0, ConcertStart.fromServer(1250, 0, 0, 1000, 10, null).contentMs());
        assertEquals(0, ConcertStart.fromServer(Long.MAX_VALUE, Long.MAX_VALUE, 0, 1000, 0, 1L).contentMs());
        assertEquals(0, ConcertStart.fromServer(1200, 1300, 0, 1000, 0, null).contentMs());
        assertEquals(1600, ConcertStart.fromServer(2000, 1500, 1000, 1000, 999, null).cueMs());
    }

    @Test public void aPartialAudienceCanStartPreparingWithOneSpeaker() throws Exception {
        // This deliberately unsupported test source cannot access a file or the
        // network. Reaching its permanent failure proves the decoder ran before
        // the distant speakers arrived. The cue is still a minute in the future.
        var stopped = new CountDownLatch(1);
        long cue = System.currentTimeMillis() + 60000;
        var session = new ConcertPlaybackSession(BlockPos.ORIGIN, 7, "unsupported", "fixture", cue, 48,
                finished -> stopped.countDown());
        try {
            assertTrue(session.accepts(7));
            assertFalse(session.accepts(6));
            assertFalse(session.accepts(8));
            session.addOrUpdateVoice(new BlockPos(0, 64, 1), cue);
            assertTrue(stopped.await(5, TimeUnit.SECONDS));
            assertFalse(session.accepts(7));
        } finally {
            session.stop();
        }
    }
}
