package com.example.client;

import com.example.audio.LyricData;
import org.junit.Test;

import static org.junit.Assert.assertTrue;

public class StageLyricsPageTest {
    @Test
    public void templateWordsAreOrdinaryLyricText() {
        var lyrics = LyricData.fromLrc("123456", "灯光", "", "[0:0]{{START_MS}} / {{PLAYING}}", "");
        String page = StageLyricsHtml.build(lyrics, 415, false, 2000);
        assertTrue(page.contains("\"text\":\"{{START_MS}} / {{PLAYING}}\""));
    }
}
