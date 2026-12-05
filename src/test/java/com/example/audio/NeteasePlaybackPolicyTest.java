package com.example.audio;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class NeteasePlaybackPolicyTest {

    @Test
    public void accountModeResolvesBeforeAnonymousOuterSource() {
        NeteasePlaybackPolicy policy = NeteasePlaybackPolicy.forConfig(true, true, true);

        assertTrue(policy.accountFirst());
        assertFalse(policy.allowOriginalBeforeFreshResolve());
        assertFalse(policy.allowOuterFallback());
    }

    @Test
    public void strictAccountModeRejectsTrialResultsAndUnverifiedCaches() {
        NeteasePlaybackPolicy policy = NeteasePlaybackPolicy.forConfig(true, true, true);

        assertFalse(policy.acceptTrialResult());
        assertFalse(policy.acceptCachedFile(false));
        assertTrue(policy.acceptCachedFile(true));
    }

    @Test
    public void verifiedFullCacheUsesSeparateNameFromAnonymousPreview() {
        assertEquals("song_1397345903.mp3",
                NeteasePlaybackPolicy.cacheFileName("song_1397345903.mp3", false));
        assertEquals("song_1397345903_full.mp3",
                NeteasePlaybackPolicy.cacheFileName("song_1397345903.mp3", true));
        assertTrue(NeteasePlaybackPolicy.isVerifiedFullCacheName("song_1397345903_full.mp3"));
        assertFalse(NeteasePlaybackPolicy.isVerifiedFullCacheName("song_1397345903.mp3"));
    }

    @Test
    public void remoteModeKeepsExistingFallbackBehavior() {
        NeteasePlaybackPolicy policy = NeteasePlaybackPolicy.forConfig(false, false, false);

        assertFalse(policy.accountFirst());
        assertTrue(policy.allowOriginalBeforeFreshResolve());
        assertTrue(policy.allowOuterFallback());
        assertTrue(policy.acceptTrialResult());
        assertTrue(policy.acceptCachedFile(false));
    }
}
