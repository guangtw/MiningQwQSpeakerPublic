package com.example.client;

import org.junit.Test;

import java.util.ArrayList;

import static org.junit.Assert.*;

public class BrowserRetirementTest {
    @Test public void cancelledBeforeCreateAndDuplicateCloseWaitForAStableView() {
        var queue=new BrowserRetirement.Pending<Object>();
        var done=new ArrayList<>();
        var view=new Object();
        queue.add(view);
        queue.add(view);
        queue.drain(0,x->false,done::add);
        queue.drain(9_000_000_000L,x->false,done::add);
        assertTrue(done.isEmpty());
        assertFalse(queue.empty());
        queue.drain(9_010_000_000L,x->true,done::add);
        queue.drain(9_010_000_001L,x->true,done::add);
        assertTrue(done.isEmpty());
        queue.add(view);
        queue.drain(9_060_000_000L,x->true,done::add);
        queue.drain(9_080_000_000L,x->true,done::add);
        assertTrue(queue.empty());
        assertEquals(1,done.size());
        assertSame(view,done.getFirst());
    }

    @Test public void aStalledCreationDoesNotHoldOtherViewsOrConsumeTheirGracePeriod() {
        var queue=new BrowserRetirement.Pending<Object>();
        var first=new Object();
        var other=new Object();
        var done=new ArrayList<>();
        queue.add(first);
        queue.add(other);
        queue.drain(-50_000_000L,x->true,done::add);
        queue.drain(0,x->x==other,done::add);
        assertEquals(1,done.size());
        assertSame(other,done.getFirst());
        queue.drain(100_000_000L,x->true,done::add);
        assertEquals(1,done.size());
        queue.drain(150_000_000L,x->true,done::add);
        assertTrue(queue.empty());
        assertSame(first,done.getLast());
    }
}
