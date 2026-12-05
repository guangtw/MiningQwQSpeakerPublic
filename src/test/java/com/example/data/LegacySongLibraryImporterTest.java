package com.example.data;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.*;

public class LegacySongLibraryImporterTest {

    @Test
    public void readsLegacyJsonWithoutChangingSourceFile() throws Exception {
        Path dir = Files.createTempDirectory("mqwq-legacy-library");
        Path file = dir.resolve("song_library.json");
        String json = """
                {
                  "songs": [
                    {"id":"42","name":"Answer","artist":"Artist","album":"Album",
                     "playUrl":"https://music/42.mp3","duration":42000}
                  ]
                }
                """;
        Files.writeString(file, json, StandardCharsets.UTF_8);

        List<WorldSong> songs = LegacySongLibraryImporter.read(file);

        assertEquals(1, songs.size());
        assertEquals("42", songs.get(0).id());
        assertEquals("Answer", songs.get(0).name());
        assertEquals(json, Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    public void missingLegacyFileProducesEmptyImport() {
        Path missing = Path.of("build", "missing-legacy-" + System.nanoTime() + ".json");
        assertEquals(List.of(), LegacySongLibraryImporter.read(missing));
    }
}
