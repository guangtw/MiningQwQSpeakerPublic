package com.example.network;

import com.example.MiningQwQMod;
import com.example.data.CatalogFields;
import com.example.audio.NeteaseMusicAPI;
import com.example.block.MusicConsoleBlockEntity;
import com.example.data.WorldMusicLibraryService;
import com.example.screen.MusicConsoleScreenHandler;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Authoritative server-side song/playlist state sync packet (S2C).
 */
public record SongListUpdatePacket(
        BlockPos consolePos,
        List<SongEntry> importedSongs,
        List<String> playQueue,
        int currentQueueIndex,
        List<PlaylistEntry> playlists,
        String currentPlaylistId,
        String currentPlaylistName) implements CustomPayload {

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "song_list_update");
    public static final CustomPayload.Id<SongListUpdatePacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, SongListUpdatePacket> CODEC = PacketCodec.of(
            SongListUpdatePacket::write,
            SongListUpdatePacket::read);

    public record SongEntry(String id, String name, String artist, String album, String playUrl, long duration) {
    }

    /**
     * 歌单元数据。trackSongIds 为该歌单曲目顺序（用于客户端按歌单过滤，避免歌单互串）。
     */
    public record PlaylistEntry(
            String playlistId,
            String name,
            String source,
            int trackCount,
            List<String> trackSongIds) {

        public PlaylistEntry {
            trackSongIds = trackSongIds != null
                    ? Collections.unmodifiableList(new ArrayList<>(trackSongIds))
                    : List.of();
            if (trackCount < 0) {
                trackCount = trackSongIds.size();
            }
        }

        public PlaylistEntry(String playlistId, String name, String source, List<String> trackSongIds) {
            this(playlistId, name, source,
                    trackSongIds != null ? trackSongIds.size() : 0,
                    trackSongIds);
        }
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);

        buf.writeInt(importedSongs.size());
        for (SongEntry song : importedSongs) {
            buf.writeString(CatalogFields.id(song.id));
            buf.writeString(CatalogFields.text(song.name, 256));
            buf.writeString(CatalogFields.text(song.artist, 256));
            buf.writeString(CatalogFields.text(song.album, 256));
            buf.writeString(CatalogFields.url(song.playUrl, 4096));
            buf.writeLong(song.duration);
        }

        buf.writeInt(playQueue.size());
        for (String songId : playQueue) {
            buf.writeString(CatalogFields.id(songId));
        }
        buf.writeInt(currentQueueIndex);

        buf.writeInt(playlists.size());
        for (PlaylistEntry playlist : playlists) {
            buf.writeString(CatalogFields.id(playlist.playlistId));
            buf.writeString(CatalogFields.text(playlist.name, 256));
            buf.writeString(CatalogFields.text(playlist.source, 64));
            List<String> trackIds = playlist.trackSongIds() != null ? playlist.trackSongIds() : List.of();
            buf.writeInt(trackIds.size());
            for (String trackId : trackIds) {
                buf.writeString(CatalogFields.id(trackId));
            }
        }
        buf.writeString(CatalogFields.id(currentPlaylistId));
        buf.writeString(CatalogFields.text(currentPlaylistName, 256));
    }

    public static SongListUpdatePacket read(PacketByteBuf buf) {
        BlockPos pos = buf.readBlockPos();

        int importedCount = buf.readInt();
        List<SongEntry> importedSongs = new ArrayList<>();
        for (int i = 0; i < importedCount; i++) {
            String id = buf.readString();
            String name = buf.readString();
            String artist = buf.readString();
            String album = buf.readString();
            String playUrl = buf.readString();
            long duration = buf.readLong();
            importedSongs.add(new SongEntry(id, name, artist, album, playUrl, duration));
        }

        int queueCount = buf.readInt();
        List<String> playQueue = new ArrayList<>();
        for (int i = 0; i < queueCount; i++) {
            playQueue.add(buf.readString());
        }
        int currentQueueIndex = buf.readInt();

        int playlistCount = buf.readInt();
        List<PlaylistEntry> playlists = new ArrayList<>();
        for (int i = 0; i < playlistCount; i++) {
            String playlistId = buf.readString();
            String name = buf.readString();
            String source = buf.readString();
            int trackCount = buf.readInt();
            if (trackCount < 0 || trackCount > 4096) throw new IllegalArgumentException("Invalid playlist size");
            List<String> trackSongIds = new ArrayList<>(Math.max(0, trackCount));
            for (int t = 0; t < trackCount; t++) {
                trackSongIds.add(buf.readString());
            }
            playlists.add(new PlaylistEntry(playlistId, name, source, trackSongIds));
        }
        String currentPlaylistId = buf.readString();
        String currentPlaylistName = buf.readString();

        return new SongListUpdatePacket(
                pos,
                importedSongs,
                playQueue,
                currentQueueIndex,
                playlists,
                currentPlaylistId,
                currentPlaylistName);
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public static void register() {
        PayloadTypeRegistry.playS2C().register(PACKET_ID, CODEC);
    }

    public static void broadcast(MusicConsoleBlockEntity console) {
        if (console.getWorld().isClient()) {
            return;
        }
        SongListUpdatePacket packet = buildFromConsole(console);
        ConsoleQueueStatePacket queuePacket = ConsoleQueueStatePacket.fromConsole(console);
        for (var player : net.fabricmc.fabric.api.networking.v1.PlayerLookup.world(
                (net.minecraft.server.world.ServerWorld) console.getWorld())) {
            ServerPlayNetworking.send(player, packet);
            ServerPlayNetworking.send(player, queuePacket);
        }
        if (console.getWorld().getServer() != null) {
            for (var player : console.getWorld().getServer().getPlayerManager().getPlayerList()) {
                if (player.currentScreenHandler instanceof MusicConsoleScreenHandler handler
                        && handler.getConsolePos() != null) {
                    ServerPlayNetworking.send(player, WorldLibrarySnapshotPacket.fromState(
                            handler.getConsolePos(), WorldMusicLibraryService.get(player.getServerWorld())));
                }
            }
        }
    }

    public static void sendToPlayer(MusicConsoleBlockEntity console, ServerPlayerEntity player) {
        if (console == null || player == null || console.getWorld() == null || console.getWorld().isClient()) {
            return;
        }
        ServerPlayNetworking.send(player, buildFromConsole(console));
        ConsoleQueueStatePacket.sendToPlayer(console, player);
        ServerPlayNetworking.send(player, WorldLibrarySnapshotPacket.fromState(
                console.getPos(), WorldMusicLibraryService.get((net.minecraft.server.world.ServerWorld) console.getWorld())));
    }

    private static SongListUpdatePacket buildFromConsole(MusicConsoleBlockEntity console) {
        BlockPos pos = console.getPos();

        List<SongEntry> importedSongs = new ArrayList<>();
        for (String songId : console.getImportedSongs()) {
            NeteaseMusicAPI.SongInfo info = console.getSongInfo(songId);
            if (info != null) {
                importedSongs.add(new SongEntry(
                        info.id,
                        info.name != null ? info.name : "",
                        info.artist != null ? info.artist : "",
                        info.album != null ? info.album : "",
                        info.playUrl != null ? info.playUrl : "",
                        info.duration));
            }
        }

        List<PlaylistEntry> playlistEntries = new ArrayList<>();
        for (MusicConsoleBlockEntity.Playlist playlist : console.getPlaylistsSnapshot()) {
            List<String> trackIds = playlist.trackSongIds() != null
                    ? new ArrayList<>(playlist.trackSongIds())
                    : new ArrayList<>();
            playlistEntries.add(new PlaylistEntry(
                    playlist.playlistId(),
                    playlist.name(),
                    playlist.source(),
                    trackIds));
        }

        return new SongListUpdatePacket(
                pos,
                importedSongs,
                console.getPlayQueue(),
                console.getCurrentQueueIndex(),
                playlistEntries,
                console.getCurrentPlaylistId(),
                console.getCurrentPlaylistName());
    }
}
