package com.example.client;

import com.example.audio.LyricData;
import com.google.gson.Gson;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Builds the standalone lyric display used by the stage presenter. */
public final class StageLyricsHtml {
    private static final Gson JSON = new Gson();
    private static final String PAGE = loadPage();

    private StageLyricsHtml() {
    }

    private record Cue(double t, String text, String tr) {
        Cue(LyricData.Line line) {
            this(Math.round(line.timeSec * 1000.0) / 1000.0, line.text,
                    line.translation.isBlank() ? null : line.translation);
        }
    }

    private record Show(String title, String artist, long position, long duration, boolean playing, List<Cue> cues) {
    }

    public static String build(LyricData data, long positionMs, boolean playing, long durationMs) {
        var lyrics = data == null ? LyricData.empty("", "", "") : data;
        var show = new Show(lyrics.title, lyrics.artist, Math.max(0, positionMs), Math.max(0, durationMs),
                playing, lyrics.lines.stream().map(Cue::new).toList());
        // Gson's default HTML escaping keeps markup in titles and lyrics inside the JSON data element.
        return PAGE.replace("<!--LYRIC_DATA-->", JSON.toJson(show));
    }

    private static String loadPage() {
        try (var stream = StageLyricsHtml.class.getResourceAsStream("stage-lyrics.html")) {
            if (stream == null) {
                throw new IllegalStateException("Missing stage-lyrics.html");
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read stage-lyrics.html", e);
        }
    }
}
