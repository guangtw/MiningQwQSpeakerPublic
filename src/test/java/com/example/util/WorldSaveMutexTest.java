package com.example.util;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WorldSaveMutexTest {

    @Before
    public void setUp() {
        WorldSaveMutex.resetForTests();
    }

    @After
    public void tearDown() {
        WorldSaveMutex.resetForTests();
    }

    @Test
    public void reentrant_sameThreadNested() {
        AtomicInteger depth = new AtomicInteger();
        WorldSaveMutex.runExclusive("outer", () -> {
            assertTrue(WorldSaveMutex.isHeldByCurrentThread());
            depth.incrementAndGet();
            WorldSaveMutex.runExclusive("inner", () -> {
                assertTrue(WorldSaveMutex.isHeldByCurrentThread());
                depth.incrementAndGet();
            });
            depth.incrementAndGet();
        });
        assertEquals(3, depth.get());
        assertFalse(WorldSaveMutex.isHeld());
    }

    @Test
    public void secondThread_waitsUntilFirstCompletes() throws Exception {
        CountDownLatch firstInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondDone = new CountDownLatch(1);
        AtomicBoolean secondRanWhileFirstHeld = new AtomicBoolean(false);
        AtomicInteger order = new AtomicInteger(0);
        AtomicInteger firstOrder = new AtomicInteger(-1);
        AtomicInteger secondOrder = new AtomicInteger(-1);

        Thread t1 = new Thread(() -> {
            WorldSaveMutex.runExclusive("first", () -> {
                firstOrder.set(order.incrementAndGet());
                firstInside.countDown();
                try {
                    assertTrue(releaseFirst.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }, "mutex-t1");

        Thread t2 = new Thread(() -> {
            try {
                assertTrue(firstInside.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            WorldSaveMutex.runExclusive("second", () -> {
                // If we get here while t1 still holds, first has not released yet
                secondRanWhileFirstHeld.set(firstOrder.get() > 0 && releaseFirst.getCount() > 0);
                secondOrder.set(order.incrementAndGet());
            });
            secondDone.countDown();
        }, "mutex-t2");

        t1.start();
        t2.start();
        assertTrue(firstInside.await(5, TimeUnit.SECONDS));
        // Give t2 time to block on lock
        Thread.sleep(100);
        releaseFirst.countDown();
        assertTrue(secondDone.await(5, TimeUnit.SECONDS));
        t1.join(5000);
        t2.join(5000);

        assertEquals(1, firstOrder.get());
        assertEquals(2, secondOrder.get());
        assertFalse("second must not run inside first's critical section", secondRanWhileFirstHeld.get());
        assertFalse(WorldSaveMutex.isHeld());
    }

    @Test
    public void callExclusive_returnsValue() {
        Integer v = WorldSaveMutex.callExclusive("ret", () -> 42);
        assertEquals(Integer.valueOf(42), v);
    }
}
