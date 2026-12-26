package com.example.audio;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class PlaybackSharingTest {
    @Test public void consentIsPerConnectionAndAnOldCallbackCannotUseANewGrant() {
        var consent=new PlaybackSharing();
        var notifications=new AtomicInteger();
        assertFalse(consent.enabled());
        assertNull(consent.request("42",10));
        assertTrue(consent.enable(notifications::incrementAndGet));
        assertFalse(consent.enable(()->fail("already enabled")));
        var previous=consent.request("42",10);
        assertNotNull(previous);
        assertNull(consent.request("42",10));
        consent.stop(true);
        consent.stop(true);
        assertEquals(1,notifications.get());
        assertTrue(consent.enable(notifications::incrementAndGet));
        var current=consent.request("42",10);
        assertFalse(consent.finish(previous,10));
        assertTrue(consent.current(current,10));
        assertTrue(consent.finish(current,10));
        assertFalse(consent.finish(current,10));
        var late=consent.request("99",18);
        consent.stop(false);
        assertFalse(consent.finish(late,23));
        assertFalse(consent.enabled());
        assertEquals(1,notifications.get());
    }

    @Test public void aConnectedServerCannotQueueUnboundedOrExpiredLookups() {
        var consent=new PlaybackSharing();
        consent.enable(()->{});
        assertNull(consent.request("-1",0));
        assertNull(consent.request("3".repeat(65),0));
        var old=consent.request("42",0);
        for (int i=0;i<15;i++) assertTrue(consent.finish(consent.request(Integer.toString(i),10),11));
        assertNull(consent.request("100",12));
        assertTrue(consent.current(old,14999));
        assertFalse(consent.finish(old,15000));
        assertNull(consent.request("100",59999));
        assertNotNull(consent.request("100",60000));
    }

    @Test public void logoutAndSourceSwitchRevokeAnyOutstandingGrantWithoutLoadingADiskAccount() {
        var config=new com.google.gson.Gson().fromJson("{}",NeteaseAudioSourceConfig.class);
        var client=PlaybackSharing.CLIENT;
        var notifications=new AtomicInteger();
        try {
            config.setMode(NeteaseSourceMode.ACCOUNT_BRIDGE);
            client.enable(notifications::incrementAndGet);
            var first=client.request("1",1);
            config.setCookie("");
            assertFalse(client.finish(first,2));
            client.enable(notifications::incrementAndGet);
            config.setMode(NeteaseSourceMode.REMOTE_PUBLIC);
            assertFalse(client.enabled());
            assertEquals(2,notifications.get());
        } finally { client.stop(false); }
    }
}
