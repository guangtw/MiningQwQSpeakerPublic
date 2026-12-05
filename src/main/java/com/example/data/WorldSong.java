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
        id = clean(id);
        name = clean(name);
        artist = clean(artist);
        album = clean(album);
        playUrl = clean(playUrl);
        duration = Math.max(0L, duration);
        albumPic = clean(albumPic);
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

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
