package com.example.audio;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LyricDataTest {

    @Test
    public void parseStandardLrcLines() {
        String lrc = "[00:12.50]第一行歌词\n[00:18.00]第二行歌词\n[01:02.125]第三行\n";
        List<LyricData.Line> lines = LyricData.parseLrc(lrc);
        assertTrue(lines.size() >= 3);
        assertEquals("第一行歌词", lines.get(0).text);
        assertEquals(12.5, lines.get(0).timeSec, 0.001);
        assertEquals("第二行歌词", lines.get(1).text);
        assertEquals(18.0, lines.get(1).timeSec, 0.001);
        assertEquals(62.125, lines.get(2).timeSec, 0.001);
    }

    @Test
    public void attachTranslationByTime() {
        String lrc = "[00:10.00]Hello\n[00:20.00]World\n";
        String tlyric = "[00:10.05]你好\n[00:20.10]世界\n";
        LyricData data = LyricData.fromLrc("123", "T", "A", lrc, tlyric);
        assertFalse(data.isEmpty());
        assertTrue(data.hasTranslation);
        assertEquals("你好", data.lines.get(0).translation);
        assertEquals("世界", data.lines.get(1).translation);
    }

    @Test
    public void malformedTagsRecoverAndMultipleTagsKeepStableOrdering() {
        String input = "[artist:abc]\r\n[bad[0:2:30][0:1.5] repeat \r\n"
                + "[00:1.500]repeat\n[00:1.500]other\n"
                + "[123:0][0:123][0:2.1234][０:１]invalid\n"
                + "[1:99.001]late [still text]\n[0:5]ti:meta\n[0:6]纯音乐，请欣赏";
        var lines = LyricData.parseLrc(input);
        assertEquals(List.of("repeat", "other", "repeat", "late [still text]"),
                lines.stream().map(line -> line.text).toList());
        assertEquals(List.of(1.5, 1.5, 2.3, 159.001),
                lines.stream().map(line -> line.timeSec).toList());
    }

    @Test
    public void sharedLyricsReachTheStageWithTimestampsAndTranslation() {
        var payload = com.example.client.StageLyricsPresenter.resolveLyricPayload(
                "123456", "Fixture", "", "prefix[00:00.25]alpha\n[0:1:125]omega",
                "[0:1.125]last line", null);
        String page = com.example.client.StageLyricsHtml.build(payload, 0L, true, 3000L);
        assertTrue(page.contains("\"t\":0.25,\"text\":\"alpha\""));
        assertTrue(page.contains("\"t\":1.125,\"text\":\"omega\",\"tr\":\"last line\""));
    }
}
