package com.example.audio.netease;

import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;

public class AccountGenerationTest {
    @After public void release() {
        NeteaseAccountGuard.clearUrlCache();
        NeteaseAccountGuard.resetCircuit();
    }

    @Test public void switchedAccountRejectsOldRepliesAndOldFailures() {
        release();
        long old=NeteaseAccountGuard.generation();
        NeteaseAccountGuard.clearUrlCache();
        NeteaseAccountGuard.cacheIfCurrent(old,"123","https://m7.music.126.net/old","standard",1,false);
        NeteaseAccountGuard.tripIfCurrent(old);
        assertNull(NeteaseAccountGuard.getCachedUrl("123","standard"));
        assertFalse(NeteaseAccountGuard.isCircuitOpen());
        long current=NeteaseAccountGuard.generation();
        NeteaseAccountGuard.cacheIfCurrent(current,"123","https://m7.music.126.net/current","standard",1,false);
        NeteaseAccountGuard.cacheIfCurrent(old,"123","https://m7.music.126.net/old","standard",1,false);
        assertEquals("https://m7.music.126.net/current",NeteaseAccountGuard.getCachedUrl("123","standard").url());
        NeteaseAccountGuard.tripIfCurrent(current);
        assertTrue(NeteaseAccountGuard.isCircuitOpen());
    }

    @Test public void unknownResponseTextNeverEntersStatus() {
        NeteaseAccountGuard.tripCircuit("private-test-response");
        assertFalse(NeteaseAccountGuard.circuitSummary().contains("private-test-response"));
        assertFalse(NeteaseAccountGuard.checkResolveAllowed("123").contains("private-test-response"));
    }
}
