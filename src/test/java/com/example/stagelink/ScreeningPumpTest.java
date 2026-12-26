package com.example.stagelink;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

public class ScreeningPumpTest {
    @Test public void onlyFillsRenderGapsAndExpiresAcrossClockWrap() {
        long start = Long.MAX_VALUE-42;
        long now = start+10*ScreeningPump.PERIOD_NS;
        assertTrue(ScreeningPump.due(start,now,0));
        assertFalse(ScreeningPump.due(start,now,now-8_000_000L));
        assertFalse(ScreeningPump.due(start,now,now+1));
        assertTrue(ScreeningPump.due(start,now,now-ScreeningPump.PERIOD_NS));
        assertFalse(ScreeningPump.due(start,start+ScreeningPump.WINDOW_NS,start));
    }

    @Test public void startingAgainAndClosingCancelOutstandingWork() throws Exception {
        var pump = new ScreeningPump();
        var entered = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var next = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                pump.start(executor,()->block(entered,cancelled));
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                pump.start(executor,()->block(next,stopped));
                assertTrue(cancelled.await(5, TimeUnit.SECONDS));
                assertTrue(next.await(5, TimeUnit.SECONDS));
                pump.stop();
                pump.stop();
                assertTrue(stopped.await(5, TimeUnit.SECONDS));
            } finally { pump.stop(); }
        }
    }

    private static void block(CountDownLatch entered, CountDownLatch cancelled) {
        entered.countDown();
        try { new CountDownLatch(1).await(5, TimeUnit.SECONDS); }
        catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            cancelled.countDown();
        }
    }
}
