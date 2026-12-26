package com.example.audio;

import com.example.audio.netease.NeteaseAccountGuard;
import org.junit.After;
import org.junit.Test;
import static com.example.audio.NeteaseAccountProfile.*;
import static org.junit.Assert.*;

public class ProfileLifetimeTest {
    private static final Snapshot FIRST = new Snapshot("fixture-a","1",false,"");
    private static final Snapshot SECOND = new Snapshot("fixture-b","2",false,"");

    @After public void reset() { clear(); }

    @Test public void accountChangeAndLogoutInvalidateDelayedReplies() {
        clear();
        long generation=NeteaseAccountGuard.generation();
        Object old=begin(generation,1,true);
        NeteaseAccountGuard.clearUrlCache();
        assertNull(begin(generation,2,true));
        Object current=begin(NeteaseAccountGuard.generation(),3,false);
        complete(current,SECOND);
        complete(old,FIRST);
        assertEquals(SECOND,get());
        NeteaseAccountGuard.clearUrlCache();
        assertFalse(get().hasUser());
        Object pending=begin(NeteaseAccountGuard.generation(),4,true);
        clear();
        complete(pending,FIRST);
        assertFalse(get().hasUser());
    }

    @Test public void coalescePendingRefreshAndRetryAfterFailure() {
        clear();
        long generation=NeteaseAccountGuard.generation();
        Object ticket=begin(generation,1,false);
        assertNotNull(ticket);
        assertNull(begin(generation,2,true));
        complete(ticket,null);
        complete(begin(generation,3,false),FIRST);
        assertEquals(FIRST,get());
        assertNull(begin(generation,4,false));
        assertNotNull(begin(generation,60_003,false));
    }
}
