package com.example.data;

import net.minecraft.nbt.NbtCompound;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class WorldMusicLibraryStateTest {

    @Test
    public void favoriteAddsSongToWorldLibraryAndSurvivesNbtRoundTrip() {
        WorldMusicLibraryState state = new WorldMusicLibraryState();
        WorldSong song = new WorldSong(
                "347230", "海阔天空", "Beyond", "乐与怒",
                "https://music.163.com/song/media/outer/url?id=347230.mp3",
                326_000L, "https://p1.music.126.net/cover.jpg");

        assertTrue(state.upsertCatalogSong(song));
        assertTrue(state.setFavorite(song.id(), true));
        assertTrue(state.isFavorite(song.id()));
        assertTrue(state.isInLibrary(song.id()));

        NbtCompound encoded = state.writeNbt(new NbtCompound(), null);
        WorldMusicLibraryState decoded = WorldMusicLibraryState.fromNbt(encoded, null);

        assertEquals(song, decoded.getSong(song.id()));
        assertTrue(decoded.isFavorite(song.id()));
        assertTrue(decoded.isInLibrary(song.id()));
        assertEquals(state.getRevision(), decoded.getRevision());
    }

    @Test
    public void legacyConsoleMergeIsIdempotentAndKeepsPlaylistOrder() {
        WorldMusicLibraryState state = new WorldMusicLibraryState();
        WorldSong first = new WorldSong("1", "One", "A", "Album", "https://a.example/1.mp3", 1_000L, "");
        WorldSong second = new WorldSong("2", "Two", "B", "Album", "https://a.example/2.mp3", 2_000L, "");
        WorldPlaylist playlist = new WorldPlaylist("netease:9", "Road Trip", "netease", List.of("2", "1"), "");

        assertTrue(state.mergeLegacyConsole("overworld:10,64,10", List.of(first, second),
                List.of("1", "2"), List.of(playlist)));
        long migratedRevision = state.getRevision();

        assertFalse(state.mergeLegacyConsole("overworld:10,64,10", List.of(first, second),
                List.of("1", "2"), List.of(playlist)));
        assertEquals(migratedRevision, state.getRevision());
        assertEquals(List.of("2", "1"), state.getPlaylist("netease:9").trackSongIds());
        assertTrue(state.hasMigratedConsole("overworld:10,64,10"));
    }

    @Test
    public void removingFavoriteDoesNotRemoveLibraryMembership() {
        WorldMusicLibraryState state = new WorldMusicLibraryState();
        WorldSong song = new WorldSong("3", "Three", "C", "", "https://a.example/3.mp3", 0L, "");
        state.upsertCatalogSong(song);
        state.setFavorite(song.id(), true);

        assertTrue(state.setFavorite(song.id(), false));
        assertFalse(state.isFavorite(song.id()));
        assertTrue(state.isInLibrary(song.id()));
    }

    @Test
    public void deletingWorldSongRemovesEveryLibraryReference() {
        WorldMusicLibraryState state = new WorldMusicLibraryState();
        WorldSong song = new WorldSong("4", "Original", "D", "", "https://a.example/4.mp3", 4L, "");
        state.upsertCatalogSong(song);
        state.setFavorite(song.id(), true);
        state.putPlaylist(new WorldPlaylist("p", "Playlist", "local", List.of("4"), ""));

        assertTrue(state.renameSong("4", "Renamed"));
        assertEquals("Renamed", state.getSong("4").name());
        assertTrue(state.removeSong("4"));
        assertNull(state.getSong("4"));
        assertFalse(state.isFavorite("4"));
        assertFalse(state.isInLibrary("4"));
        assertEquals(List.of(), state.getPlaylist("p").trackSongIds());
    }
}
