package com.example.data;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class WorldMusicLibraryServiceTest {

    @org.junit.Rule public org.junit.rules.TemporaryFolder temp = new org.junit.rules.TemporaryFolder();

    @Test
    public void repairedLegacyLibraryCanBeImportedAfterMalformedJson() throws Exception {
        var file = temp.newFile().toPath();
        var state = new WorldMusicLibraryState();
        java.nio.file.Files.writeString(file, "{");
        assertFalse(WorldMusicLibraryService.importLegacyFile(state, file));
        assertFalse(state.isLegacyConfigImported());
        java.nio.file.Files.writeString(file, "{\"songs\":[{\"id\":\"qa\",\"name\":\"QA\"}]}");
        assertTrue(WorldMusicLibraryService.importLegacyFile(state, file));
        assertNotNull(state.getSong("qa"));
    }

    @Test
    public void legacyConfigIsImportedOnlyOnceAndBecomesLibraryContent() {
        WorldMusicLibraryState state = new WorldMusicLibraryState();
        WorldSong song = new WorldSong("9", "Legacy", "Artist", "", "https://a.example/9.mp3", 9L, "");

        assertTrue(WorldMusicLibraryService.importLegacyConfigOnce(state, List.of(song)));
        long revision = state.getRevision();
        assertTrue(state.isLegacyConfigImported());
        assertTrue(state.isInLibrary("9"));

        assertFalse(WorldMusicLibraryService.importLegacyConfigOnce(state,
                List.of(new WorldSong("10", "Late", "", "", "", 0L, ""))));
        assertEquals(revision, state.getRevision());
        assertNull(state.getSong("10"));
    }
}
