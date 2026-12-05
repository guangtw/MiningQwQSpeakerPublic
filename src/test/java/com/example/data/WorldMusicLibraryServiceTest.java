package com.example.data;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class WorldMusicLibraryServiceTest {

    @Test
    public void legacyConfigIsImportedOnlyOnceAndBecomesLibraryContent() {
        WorldMusicLibraryState state = new WorldMusicLibraryState();
        WorldSong song = new WorldSong("9", "Legacy", "Artist", "", "https://a/9.mp3", 9L, "");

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
