package com.example.network;

import com.example.audio.queue.PlaybackMode;
import com.example.audio.queue.QueueEntry;
import com.example.data.WorldMusicLibraryState;
import com.example.data.WorldPlaylist;
import com.example.data.WorldSong;
import io.netty.buffer.Unpooled;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class MusicPlatformPacketCodecTest {

    @Test
    public void worldLibrarySnapshotRoundTripKeepsArtworkFavoritesAndPlaylistOrder() {
        WorldMusicLibraryState state = new WorldMusicLibraryState();
        WorldSong song = new WorldSong("1", "Song", "Artist", "Album", "https://a.example/1.mp3", 1000L,
                "https://a.example/cover.jpg");
        state.upsertCatalogSong(song);
        state.setFavorite("1", true);
        state.putPlaylist(new WorldPlaylist("p", "Playlist", "netease", List.of("1"), "https://a.example/p.jpg"));
        WorldLibrarySnapshotPacket original = WorldLibrarySnapshotPacket.fromState(BlockPos.ORIGIN, state);

        PacketByteBuf buffer = new PacketByteBuf(Unpooled.buffer());
        original.write(buffer);
        WorldLibrarySnapshotPacket decoded = WorldLibrarySnapshotPacket.read(buffer);

        assertEquals(original.revision(), decoded.revision());
        assertEquals("https://a.example/cover.jpg", decoded.songs().get(0).albumPic());
        assertEquals(List.of("1"), decoded.favoriteSongIds());
        assertEquals(List.of("1"), decoded.playlists().get(0).trackSongIds());
    }

    @Test
    public void queueStateRoundTripKeepsDuplicateEntriesAndMode() {
        ConsoleQueueStatePacket original = new ConsoleQueueStatePacket(
                BlockPos.ORIGIN,
                7L,
                PlaybackMode.SHUFFLE,
                12L,
                List.of(new QueueEntry(11L, "a"), new QueueEntry(12L, "a"), new QueueEntry(13L, "b")));

        PacketByteBuf buffer = new PacketByteBuf(Unpooled.buffer());
        original.write(buffer);
        ConsoleQueueStatePacket decoded = ConsoleQueueStatePacket.read(buffer);

        assertEquals(PlaybackMode.SHUFFLE, decoded.mode());
        assertEquals(12L, decoded.currentEntryId());
        assertEquals(List.of("a", "a", "b"), decoded.entries().stream().map(QueueEntry::songId).toList());
    }

    @Test
    public void playContextCommandCarriesVisibleSearchMetadata() {
        ConsoleQueueCommandPacket original = ConsoleQueueCommandPacket.playContext(
                BlockPos.ORIGIN,
                List.of(
                        new WorldSong("1", "One", "A", "", "https://a.example/1.mp3", 1L, "https://a.example/1.jpg"),
                        new WorldSong("2", "Two", "B", "", "https://a.example/2.mp3", 2L, "https://a.example/2.jpg")),
                1);

        PacketByteBuf buffer = new PacketByteBuf(Unpooled.buffer());
        original.write(buffer);
        ConsoleQueueCommandPacket decoded = ConsoleQueueCommandPacket.read(buffer);

        assertEquals(ConsoleQueueCommandPacket.Action.PLAY_CONTEXT, decoded.action());
        assertEquals(1, decoded.targetIndex());
        assertEquals(List.of("1", "2"), decoded.contextSongs().stream().map(WorldSong::id).toList());
    }

    @Test
    public void favoriteCommandRoundTripCarriesWorldRevisionAndDesiredState() {
        WorldLibraryCommandPacket original = new WorldLibraryCommandPacket(
                BlockPos.ORIGIN,
                WorldLibraryCommandPacket.Action.SET_FAVORITE,
                23L,
                "song-7",
                "",
                true);

        PacketByteBuf buffer = new PacketByteBuf(Unpooled.buffer());
        original.write(buffer);
        WorldLibraryCommandPacket decoded = WorldLibraryCommandPacket.read(buffer);

        assertEquals(WorldLibraryCommandPacket.Action.SET_FAVORITE, decoded.action());
        assertEquals(23L, decoded.expectedRevision());
        assertEquals("song-7", decoded.songId());
        assertTrue(decoded.enabled());
    }

    @Test
    public void libraryRequestRoundTripKeepsConsolePosition() {
        WorldLibraryRequestPacket original = new WorldLibraryRequestPacket(new BlockPos(4, 5, 6));
        PacketByteBuf buffer = new PacketByteBuf(Unpooled.buffer());
        original.write(buffer);

        assertEquals(original, WorldLibraryRequestPacket.read(buffer));
    }

    @Test
    public void sharedUrlEmptyPayloadRemainsACompatibleRequestSentinel() {
        SharedPlayUrlPacket request = new SharedPlayUrlPacket("3399839173", "", "", 0);
        PacketByteBuf buffer = new PacketByteBuf(Unpooled.buffer());
        request.write(buffer);

        assertEquals(request, SharedPlayUrlPacket.read(buffer));
    }

    @Test
    public void webScreenUrlRoundTripKeepsOriginAndNavigationUrl() {
        SetWebScreenUrlPacket original = new SetWebScreenUrlPacket(
                new BlockPos(12, 64, -7),
                "https://www.bilibili.com/video/BV1example");
        PacketByteBuf buffer = new PacketByteBuf(Unpooled.buffer());
        original.write(buffer);

        assertEquals(original, SetWebScreenUrlPacket.read(buffer));
    }
}
