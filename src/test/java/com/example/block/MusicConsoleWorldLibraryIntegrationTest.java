package com.example.block;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class MusicConsoleWorldLibraryIntegrationTest {

    @Test
    public void consoleUsesWorldLibraryInsteadOfWritableGlobalConfigStore() throws Exception {
        String source = Files.readString(
                Path.of("src/main/java/com/example/block/MusicConsoleBlockEntity.java"),
                StandardCharsets.UTF_8);

        assertTrue(source.contains("WorldMusicLibraryService.get(serverWorld)"));
        assertTrue(source.contains("mergeLegacyConsole("));
        assertTrue(source.contains("worldState.upsertCatalogSong("));
        assertTrue(source.contains("worldState.putPlaylist("));
        assertTrue(source.contains("removePlaylistFromWorldLibrary("));
        assertFalse(source.contains("PersistentSongLibrary.upsertSong("));
        assertFalse(source.contains("PersistentSongLibrary.removeSong("));
        assertFalse(source.contains("PersistentSongLibrary.mergeIfAbsent("));
        assertFalse(Files.exists(Path.of("src/main/java/com/example/data/PersistentSongLibrary.java")));
    }
}
