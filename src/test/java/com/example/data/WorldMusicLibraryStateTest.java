package com.example.data;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class WorldMusicLibraryStateTest {

    @Test public void temporaryReferencesRequestOneNormalSaveWithoutChangingSongIdentity() {
        var root = new NbtCompound();
        var songs = new NbtList();
        var song = new NbtCompound();
        song.putString("Id","fixture");
        song.putString("Name","原名");
        song.putString("PlayUrl","https://stage.example/track?signature=mq-test");
        song.putString("AlbumPic","https://img.example/art.png");
        songs.add(song);
        root.put("Songs",songs);
        var lists = new NbtList();
        var list = new NbtCompound();
        list.putString("PlaylistId","tour");
        list.putString("CoverUrl","https://stage.example/art?token=private");
        lists.add(list);
        root.put("Playlists",lists);

        var repaired = WorldMusicLibraryState.fromNbt(root,null);
        assertTrue(repaired.isDirty());
        assertEquals("原名",repaired.getSong("fixture").name());
        assertEquals("",repaired.getSong("fixture").playUrl());
        assertEquals("https://img.example/art.png",repaired.getSong("fixture").albumPic());
        assertEquals("",repaired.getPlaylist("tour").coverUrl());
        var saved = repaired.writeNbt(new NbtCompound(),null);
        assertFalse(saved.toString().contains("signature="));
        assertFalse(saved.toString().contains("token="));
        assertFalse(WorldMusicLibraryState.fromNbt(saved,null).isDirty());
        root.putInt("SchemaVersion",WorldMusicLibraryState.CURRENT_SCHEMA_VERSION+1);
        assertFalse(WorldMusicLibraryState.fromNbt(root,null).isDirty());
    }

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
