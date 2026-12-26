package com.example.data;

import com.example.audio.NeteaseMusicAPI;

/** Immutable song metadata stored in the world music catalog. */
public record WorldSong(
        String id,
        String name,
        String artist,
        String album,
        String playUrl,
        long duration,
        String albumPic) {

    public WorldSong {
        id = CatalogFields.id(id);
        name = CatalogFields.text(name, 256);
        artist = CatalogFields.text(artist, 256);
        album = CatalogFields.text(album, 256);
        playUrl = CatalogFields.url(playUrl, 4096);
        duration = Math.max(0L, duration);
        albumPic = CatalogFields.url(albumPic, 2048);
    }

    public boolean isValid() {
        return !id.isBlank();
    }

    public static WorldSong fromSongInfo(NeteaseMusicAPI.SongInfo song) {
        if (song == null) {
            return null;
        }
        return new WorldSong(song.id, song.name, song.artist, song.album,
                song.playUrl, song.duration, song.albumPic);
    }

    public NeteaseMusicAPI.SongInfo toSongInfo() {
        NeteaseMusicAPI.SongInfo song = new NeteaseMusicAPI.SongInfo();
        song.id = id;
        song.name = name;
        song.artist = artist;
        song.album = album;
        song.playUrl = playUrl;
        song.duration = duration;
        song.albumPic = albumPic;
        return song;
    }
}
