package com.example.audio;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class SharedPlayUrlRelayTest {
    private static final String CLIP="https://m.music.126.net/example.mp3";

    @Test public void onlyAnExplicitProviderMayAnswerItsOwnActiveServerRequest() {
        var a=java.util.UUID.randomUUID();
        var b=java.util.UUID.randomUUID();
        var relay=new SharedPlayUrlRelay(1000);
        assertNull(relay.request("10",0));
        relay.volunteer(a);
        assertNull(relay.answer(a,"10",CLIP,"standard",0,0));
        assertEquals(a,relay.request("10",1));
        assertNull(relay.request("10",2));
        assertNull(relay.answer(b,"10",CLIP,"standard",0,3));
        assertNull(relay.answer(a,"11",CLIP,"standard",0,3));
        assertNull(relay.answer(a,"10","https://music.126.net.invalid/","standard",0,3));
        assertEquals(a,relay.answer(a,"10",CLIP,"standard",0,4).owner());
        assertNull(relay.answer(a,"10",CLIP,"standard",0,5));
        assertEquals(a,relay.request("12",6));
        assertNull(relay.answer(a,"12",CLIP,"standard",0,15006));
        relay.clear();
        assertNull(relay.request("10",15010));
    }

    @Test public void withdrawalRemovesOnlyTheOwnersWaitingAndRetainedSongs() {
        var a=java.util.UUID.randomUUID();
        var b=java.util.UUID.randomUUID();
        var relay=new SharedPlayUrlRelay(1000);
        relay.volunteer(a);
        relay.volunteer(b);
        assertEquals(a,relay.request("20",0));
        assertEquals(b,relay.request("21",0));
        assertEquals(a,relay.request("22",0));
        relay.answer(a,"20",CLIP,"standard",0,1);
        relay.answer(b,"21",CLIP,"standard",0,1);
        assertEquals(java.util.Set.of("20","22"),java.util.Set.copyOf(relay.withdraw(a)));
        assertEquals(0,relay.withdraw(a).size());
        assertNull(relay.get("20",3));
        assertNull(relay.answer(a,"22",CLIP,"standard",0,3));
        assertEquals("21",relay.snapshot(3).getFirst().songId());
        assertEquals(b,relay.request("22",4));
    }


    @Test
    public void retainsValidEntryForPlaybackAndJoinReplay() {
        SharedPlayUrlRelay relay = new SharedPlayUrlRelay(1_000L);
        relay.put("3399839173", "https://m.music.126.net/song.mp3", "lossless", 999_000, 10_000L);

        SharedPlayUrlRelay.Entry entry = relay.get("3399839173", 10_500L);

        assertEquals("https://m.music.126.net/song.mp3", entry.url());
        assertEquals(1, relay.snapshot(10_500L).size());
    }

    @Test
    public void expiredEntryIsNotReplayed() {
        SharedPlayUrlRelay relay = new SharedPlayUrlRelay(1_000L);
        relay.put("3399839173", "https://m.music.126.net/song.mp3", "lossless", 999_000, 10_000L);

        assertNull(relay.get("3399839173", 11_000L));
        assertEquals(0, relay.snapshot(11_000L).size());
    }
}
