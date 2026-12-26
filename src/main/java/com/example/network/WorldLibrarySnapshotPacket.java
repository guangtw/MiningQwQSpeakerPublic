package com.example.network;

import com.example.MiningQwQMod;
import com.example.data.WorldMusicLibraryState;
import com.example.data.WorldPlaylist;
import com.example.data.WorldSong;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;

/** Full world-library snapshot sent when a console UI opens or needs resynchronization. */
public record WorldLibrarySnapshotPacket(
        BlockPos consolePos,
        long revision,
        List<WorldSong> songs,
        List<String> librarySongIds,
        List<String> favoriteSongIds,
        List<WorldPlaylist> playlists) implements CustomPayload {
    public static final int MAX_SONGS = 4096;
    public static final int MAX_PLAYLISTS = 512;
    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "world_library_snapshot");
    public static final CustomPayload.Id<WorldLibrarySnapshotPacket> PACKET_ID = new CustomPayload.Id<>(ID);
    public static final PacketCodec<PacketByteBuf, WorldLibrarySnapshotPacket> CODEC = PacketCodec.of(
            WorldLibrarySnapshotPacket::write, WorldLibrarySnapshotPacket::read);

    public WorldLibrarySnapshotPacket {
        songs = songs == null ? List.of() : List.copyOf(songs.subList(0, Math.min(MAX_SONGS, songs.size())));
        librarySongIds = boundedIds(librarySongIds, MAX_SONGS);
        favoriteSongIds = boundedIds(favoriteSongIds, MAX_SONGS);
        playlists = playlists == null
                ? List.of()
                : List.copyOf(playlists.subList(0, Math.min(MAX_PLAYLISTS, playlists.size())));
    }

    public static WorldLibrarySnapshotPacket fromState(BlockPos consolePos, WorldMusicLibraryState state) {
        return new WorldLibrarySnapshotPacket(
                consolePos,
                state.getRevision(),
                new ArrayList<>(state.songsSnapshot().values()),
                new ArrayList<>(state.librarySongIdsSnapshot()),
                new ArrayList<>(state.favoriteSongIdsSnapshot()),
                state.playlistsSnapshot());
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
        buf.writeLong(revision);
        buf.writeInt(songs.size());
        for (WorldSong song : songs) {
            writeSong(buf, song);
        }
        writeIds(buf, librarySongIds);
        writeIds(buf, favoriteSongIds);
        buf.writeInt(playlists.size());
        for (WorldPlaylist playlist : playlists) {
            buf.writeString(playlist.playlistId(), 256);
            buf.writeString(playlist.name(), 256);
            buf.writeString(playlist.source(), 64);
            buf.writeString(playlist.coverUrl(), 2048);
            writeIds(buf, playlist.trackSongIds());
        }
    }

    public static WorldLibrarySnapshotPacket read(PacketByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        long revision = buf.readLong();
        int songCount = readCount(buf, MAX_SONGS);
        ArrayList<WorldSong> songs = new ArrayList<>(songCount);
        for (int i = 0; i < songCount; i++) {
            songs.add(readSong(buf));
        }
        List<String> libraryIds = readIds(buf, MAX_SONGS);
        List<String> favoriteIds = readIds(buf, MAX_SONGS);
        int playlistCount = readCount(buf, MAX_PLAYLISTS);
        ArrayList<WorldPlaylist> playlists = new ArrayList<>(playlistCount);
        for (int i = 0; i < playlistCount; i++) {
            String playlistId = buf.readString(256);
            String name = buf.readString(256);
            String source = buf.readString(64);
            String coverUrl = buf.readString(2048);
            List<String> trackSongIds = readIds(buf, MAX_SONGS);
            playlists.add(new WorldPlaylist(playlistId, name, source, trackSongIds, coverUrl));
        }
        return new WorldLibrarySnapshotPacket(pos, revision, songs, libraryIds, favoriteIds, playlists);
    }

    public static void register() {
        PayloadTypeRegistry.playS2C().register(PACKET_ID, CODEC);
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    static void writeSong(PacketByteBuf buf, WorldSong song) {
        buf.writeString(song.id(), 256);
        buf.writeString(song.name(), 256);
        buf.writeString(song.artist(), 256);
        buf.writeString(song.album(), 256);
        buf.writeString(song.playUrl(), 4096);
        buf.writeLong(song.duration());
        buf.writeString(song.albumPic(), 2048);
    }

    static WorldSong readSong(PacketByteBuf buf) {
        return new WorldSong(
                buf.readString(256), buf.readString(256), buf.readString(256), buf.readString(256),
                buf.readString(4096), buf.readLong(), buf.readString(2048));
    }

    private static void writeIds(PacketByteBuf buf, List<String> ids) {
        List<String> bounded = boundedIds(ids, MAX_SONGS);
        buf.writeInt(bounded.size());
        for (String id : bounded) {
            buf.writeString(id, 256);
        }
    }

    private static List<String> readIds(PacketByteBuf buf, int maximum) {
        int count = readCount(buf, maximum);
        ArrayList<String> ids = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            ids.add(buf.readString(256));
        }
        return List.copyOf(ids);
    }

    private static int readCount(PacketByteBuf buf, int maximum) {
        int count = buf.readInt();
        if (count < 0 || count > maximum) {
            throw new IllegalArgumentException("Invalid collection size: " + count);
        }
        return count;
    }

    private static List<String> boundedIds(List<String> ids, int maximum) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return ids.stream().limit(maximum).map(com.example.data.CatalogFields::id).toList();
    }
}
