package com.example.audio;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class SharedPlayUrlRelayTest {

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
