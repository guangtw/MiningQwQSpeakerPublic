package com.example.stagelink;

import java.util.ArrayDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class RelayNegotiationsTest {
    @Test public void aFullRoomAndItsMonitorFitWithoutUnlimitedSubmissions() {
        var tasks=new ArrayDeque<Runnable>();
        var gate=new RelayNegotiations(100,tasks::add);
        var count=new AtomicInteger();
        var cancelled=new AtomicBoolean();
        for (int i=0;i<203;i++) {
            assertTrue(gate.submit(cancelled::get,count::incrementAndGet,()->fail("unexpected deadline")));
        }
        assertFalse(gate.submit(()->false,()->fail("over admission limit"),()->fail()));
        assertEquals(0,count.get());
        cancelled.set(true);
        while (!tasks.isEmpty()) tasks.remove().run();
        assertEquals(0,count.get());
        assertTrue(gate.submit(()->false,count::incrementAndGet,()->fail()));
        tasks.remove().run();
        assertEquals(1,count.get());
    }

    @Test public void simultaneousJoinsNeverRaiseTheHttpConcurrencyLimit() throws Exception {
        int active=RelayNegotiations.ACTIVE;
        var entered=new CountDownLatch(active);
        var release=new CountDownLatch(1);
        var finished=new CountDownLatch(202);
        var inFlight=new AtomicInteger();
        var maximum=new AtomicInteger();
        var rejected=new AtomicInteger();
        try (var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var gate=new RelayNegotiations(active,203,TimeUnit.SECONDS.toNanos(10),executor);
            try {
                for (int i=0;i<202;i++) assertTrue(gate.submit(()->false,()->{
                    maximum.accumulateAndGet(inFlight.incrementAndGet(),Math::max);
                    entered.countDown();
                    try { release.await(); }
                    catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                    finally { inFlight.decrementAndGet();finished.countDown(); }
                },()->{ rejected.incrementAndGet();finished.countDown(); }));
                assertTrue(entered.await(5,TimeUnit.SECONDS));
                assertEquals(48,inFlight.get());
            } finally { release.countDown(); }
            assertTrue(finished.await(5,TimeUnit.SECONDS));
        }
        assertEquals(48,maximum.get());
        assertEquals(0,rejected.get());
    }

    @Test public void expirationDoesNotSendAndReleasesAdmission() {
        var gate=new RelayNegotiations(1,1,0,Runnable::run);
        var timeouts=new AtomicInteger();
        for (int i=0;i<3;i++)
            assertTrue(gate.submit(()->false,()->fail("expired request"),timeouts::incrementAndGet));
        assertEquals(3,timeouts.get());
        assertTrue(gate.submit(()->true,()->fail("revoked"),()->fail("revoked timeout")));
    }

    @Test public void aFailureDoesNotLeakEitherPermit() {
        var gate=new RelayNegotiations(1,1,TimeUnit.SECONDS.toNanos(5),Runnable::run);
        assertThrows(IllegalStateException.class,()->gate.submit(()->false,
                ()->{ throw new IllegalStateException(); },()->fail()));
        var delivered=new AtomicBoolean();
        assertTrue(gate.submit(()->false,()->delivered.set(true),()->fail()));
        assertTrue(delivered.get());
    }
}
