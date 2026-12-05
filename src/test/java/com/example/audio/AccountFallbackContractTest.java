package com.example.audio;

import com.example.audio.netease.NeteaseAccountGuard;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

public class AccountFallbackContractTest {
    private static final String ID = "fixture-a";
    private static final String PREVIEW = "http://127.0.0.1/preview";
    private static final String FULL = "http://127.0.0.1/complete";

    @Before
    public void isolate() {
        NeteaseAccountGuard.clearUrlCache();
        NeteaseAccountGuard.tripCircuit("fixture");
    }

    @After
    public void release() {
        NeteaseAccountGuard.clearUrlCache();
        NeteaseAccountGuard.resetCircuit();
    }

    @Test
    public void openCircuitCannotReturnPreviewWhenPolicyRejectsIt() {
        NeteaseAccountGuard.putCachedUrl(ID, PREVIEW, "hires", 0, true);
        assertNull(NeteaseMusicAPI.cachedAccountFallback(ID, "hires", true));
        assertEquals(PREVIEW, NeteaseMusicAPI.cachedAccountFallback(ID, "hires", false).url());
    }

    @Test
    public void openCircuitRetainsPermittedExactQualityAndRejectsMisses() {
        NeteaseAccountGuard.putCachedUrl(ID, FULL, "lossless", 123, false);
        assertNull(NeteaseMusicAPI.cachedAccountFallback(ID, "hires", false));
        assertEquals(FULL, NeteaseMusicAPI.cachedAccountFallback(ID, "lossless", true).url());
        assertNull(NeteaseMusicAPI.cachedAccountFallback("fixture-b", "lossless", true));
    }

    @Test
    public void invalidationIsScopedToTheEntireSongAndExpiryRejectsOldEntries() {
        NeteaseAccountGuard.putCachedUrl(ID, FULL, "hires", 1, false);
        NeteaseAccountGuard.putCachedUrl(ID, PREVIEW, "standard", 1, true);
        NeteaseAccountGuard.putCachedUrl(ID + "1", FULL, "hires", 1, false);
        NeteaseAccountGuard.invalidateUrl(ID);
        assertNull(NeteaseAccountGuard.getCachedUrl(ID, "hires"));
        assertNull(NeteaseAccountGuard.getCachedUrl(ID, "standard"));
        assertNotNull(NeteaseAccountGuard.getCachedUrl(ID + "1", "hires"));
        assertFalse(new NeteaseAccountGuard.CachedUrl(FULL, "hires", 1, false, 0).valid());
        NeteaseAccountGuard.clearUrlCache();
        assertNull(NeteaseAccountGuard.getCachedUrl(ID + "1", "hires"));
    }

    @Test
    public void responseCodesAreExactRegardlessOfJsonSpacing() {
        assertTrue(NeteaseAccountGuard.looksLikeAuthFailure(200, "{\"code\": 401}"));
        assertFalse(NeteaseAccountGuard.looksLikeAuthFailure(200, "{\"code\":4010}"));
        assertTrue(NeteaseAccountGuard.looksLikeAuthFailure(403, ""));
        assertFalse(NeteaseAccountGuard.looksLikeAuthFailure(503, "fixture unavailable"));
    }
}
