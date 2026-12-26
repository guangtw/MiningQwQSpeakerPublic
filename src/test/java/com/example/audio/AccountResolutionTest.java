package com.example.audio;

import org.junit.Test;
import static com.example.audio.netease.NeteaseAccountGuard.*;
import static org.junit.Assert.*;

public class AccountResolutionTest {
    @Test public void aSingleUnavailableTrackDoesNotDisableOtherTracks() {
        assertFalse(looksLikeAuthFailure(200, "{\"code\":200,\"data\":[{\"code\":403}]}"));
        assertTrue(looksLikeAuthFailure(200, "{\"code\":301}"));
        assertTrue(looksLikeAuthFailure(401, "{}"));
    }

    @Test public void accountChangeClearsThrottleAndUrls() {
        markResolved("688");
        putCachedUrl("688", "https://m7.music.126.net/a", "standard", 128000, false);
        assertNotNull(checkResolveAllowed("688"));
        clearUrlCache();
        assertNull(checkResolveAllowed("688"));
        assertNull(getCachedUrl("688", "standard"));
    }

    @Test public void unknownLevelDoesNotClaimBitDepth() {
        PlaybackQualityState.setFromLevel("future", 1600000);
        assertEquals("高码率", PlaybackQualityState.getDisplay());
        PlaybackQualityState.clear();
    }
}
