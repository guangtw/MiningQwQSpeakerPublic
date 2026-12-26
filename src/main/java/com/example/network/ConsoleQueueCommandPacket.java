package com.example.network;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.audio.queue.PlaybackMode;
import com.example.block.MusicConsoleBlockEntity;
import com.example.data.WorldSong;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;

/** Client queue mutation request. Server validates console access and expected revision. */
public record ConsoleQueueCommandPacket(
        BlockPos consolePos,
        Action action,
        long expectedRevision,
        long entryId,
        int targetIndex,
        String songId,
        PlaybackMode mode,
        List<WorldSong> contextSongs, List<Integer> indices) implements CustomPayload {
    public ConsoleQueueCommandPacket(BlockPos pos, Action action, long revision, long entry, int index,
                                     String songId, PlaybackMode mode, List<WorldSong> songs) {
        this(pos, action, revision, entry, index, songId, mode, songs, List.of());
    }

    public enum Action {
        PLAY_CONTEXT,
        PLAY_NEXT,
        ADD_TO_END,
        MOVE_ENTRY,
        REMOVE_ENTRY,
        CLEAR_UP_NEXT,
        SET_MODE, JUMP, INSERT_NOW, INSERT_NEXT, FAVORITE_RESULT, PLAY_LIBRARY, APPEND_LIBRARY, DELETE_LIBRARY, REMOVE_FROM_LIST;

        private boolean usesIndices() {
            return this == PLAY_LIBRARY || this == APPEND_LIBRARY || this == DELETE_LIBRARY || this == REMOVE_FROM_LIST;
        }
    }

    public static final int MAX_CONTEXT_SONGS = 4096;
    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "console_queue_command");
    public static final CustomPayload.Id<ConsoleQueueCommandPacket> PACKET_ID = new CustomPayload.Id<>(ID);
    public static final PacketCodec<PacketByteBuf, ConsoleQueueCommandPacket> CODEC = PacketCodec.of(
            ConsoleQueueCommandPacket::write, ConsoleQueueCommandPacket::read);

    public ConsoleQueueCommandPacket {
        action = action != null ? action : Action.ADD_TO_END;
        songId = songId == null ? "" : songId.trim();
        mode = mode != null ? mode : PlaybackMode.REPEAT_ALL;
        contextSongs = contextSongs == null
                ? List.of()
                : List.copyOf(contextSongs.subList(0, Math.min(MAX_CONTEXT_SONGS, contextSongs.size())));
        indices = List.copyOf(indices);
        if (indices.size() > MAX_CONTEXT_SONGS) throw new IllegalArgumentException("Too many tracks");
        if (action == Action.PLAY_CONTEXT) {
            targetIndex = contextSongs.isEmpty() ? 0 : Math.max(0, Math.min(targetIndex, contextSongs.size() - 1));
        }
    }

    public static ConsoleQueueCommandPacket playContext(BlockPos pos, List<WorldSong> songs, int selectedIndex) {
        return new ConsoleQueueCommandPacket(pos, Action.PLAY_CONTEXT, -1L, 0L, selectedIndex,
                "", PlaybackMode.REPEAT_ALL, songs);
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
        buf.writeEnumConstant(action);
        buf.writeLong(expectedRevision);
        buf.writeLong(entryId);
        buf.writeInt(targetIndex);
        buf.writeString(songId, 256);
        buf.writeEnumConstant(mode);
        if (action.usesIndices()) {
            buf.writeInt(indices.size());
            for (int index : indices) buf.writeInt(index);
            return;
        }
        buf.writeInt(contextSongs.size());
        for (WorldSong song : contextSongs) {
            WorldLibrarySnapshotPacket.writeSong(buf, song);
        }
    }

    public static ConsoleQueueCommandPacket read(PacketByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        Action action = buf.readEnumConstant(Action.class);
        long expectedRevision = buf.readLong();
        long entryId = buf.readLong();
        int targetIndex = buf.readInt();
        String songId = buf.readString(256);
        PlaybackMode mode = buf.readEnumConstant(PlaybackMode.class);
        int count = buf.readInt();
        if (count < 0 || count > MAX_CONTEXT_SONGS) {
            throw new IllegalArgumentException("Invalid context size: " + count);
        }
        if (action.usesIndices()) {
            var ids = new ArrayList<Integer>(count);
            for (int i=0; i<count; i++) ids.add(buf.readInt());
            return new ConsoleQueueCommandPacket(pos, action, expectedRevision, entryId, targetIndex,
                    songId, mode, List.of(), ids);
        }
        ArrayList<WorldSong> songs = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            songs.add(WorldLibrarySnapshotPacket.readSong(buf));
        }
        return new ConsoleQueueCommandPacket(pos, action, expectedRevision, entryId, targetIndex,
                songId, mode, songs);
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);
        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) ->
                context.server().execute(() -> {
                    var world = context.player().getServerWorld();
                    var blockEntity = LoadedWorldAccess.getBlockEntity(world, packet.consolePos());
                    if (!(blockEntity instanceof MusicConsoleBlockEntity console)
                            || !ConsoleAccessControl.canControlConsole(context.player(), console)) {
                        return;
                    }

                    if (!ConsoleAccessControl.allow(context.player(), "queue", 50)) return;
                    for (var track : packet.contextSongs()) {
                        if (!com.example.stagelink.Asset.acceptable(track.id(),track.playUrl(),track.duration())) return;
                    }
                    boolean synchronizedState = true;
                    switch (packet.action()) {
                        case JUMP -> synchronizedState = console.jumpToEntry(packet.entryId(), packet.expectedRevision());
                        case INSERT_NEXT, INSERT_NOW, FAVORITE_RESULT -> {
                            if (packet.contextSongs().size() != 1) return;
                            var song = packet.contextSongs().getFirst();
                            if (!song.isValid()) return;
                            if (packet.action() == Action.FAVORITE_RESULT) {
                                var state = com.example.data.WorldMusicLibraryService.get(world);
                                state.upsertCatalogSong(song);
                                state.setFavorite(song.id(), true);
                                console.refreshFromWorldLibrary();
                                WorldLibraryCommandPacket.broadcastSnapshot(console, state);
                            } else console.insertOnlineSong(song, packet.action() == Action.INSERT_NOW);
                        }
                        case PLAY_LIBRARY, APPEND_LIBRARY, DELETE_LIBRARY, REMOVE_FROM_LIST -> {
                            var state = com.example.data.WorldMusicLibraryService.get(world);
                            var snapshot = WorldLibrarySnapshotPacket.fromState(packet.consolePos(), state);
                            if (packet.expectedRevision() != snapshot.revision() || packet.indices().isEmpty()) {
                                ServerPlayNetworking.send(context.player(), snapshot);
                                return;
                            }
                            var songs = new ArrayList<WorldSong>();
                            for (int i : packet.indices()) {
                                if (i < 0 || i >= snapshot.songs().size()) return;
                                songs.add(snapshot.songs().get(i));
                            }
                            if (packet.action()==Action.REMOVE_FROM_LIST) {
                                var remove=songs.stream().map(WorldSong::id).collect(java.util.stream.Collectors.toSet());
                                if(!state.removeFromPlaylist(packet.songId(),remove)) return;
                                console.refreshFromWorldLibrary();
                                WorldLibraryCommandPacket.broadcastSnapshot(console,state);
                            } else if (packet.action() == Action.PLAY_LIBRARY) {
                                console.prepareMusicIntent();
                                console.replacePlaybackContext(songs, packet.targetIndex());
                            } else if (packet.action() == Action.APPEND_LIBRARY) {
                                console.appendCatalogSongs(songs);
                            } else {
                                console.removeImportedSongs(songs.stream().map(WorldSong::id)
                                        .collect(java.util.stream.Collectors.toSet()));
                                WorldLibraryCommandPacket.broadcastSnapshot(console, state);
                            }
                        }
                        case PLAY_CONTEXT -> console.replacePlaybackContext(packet.contextSongs(), packet.targetIndex());
                        case PLAY_NEXT -> console.queuePlayNext(packet.songId());
                        case ADD_TO_END -> console.queueAddToEnd(packet.songId());
                        case MOVE_ENTRY -> synchronizedState = console.moveQueueEntry(
                                packet.entryId(), packet.targetIndex(), packet.expectedRevision());
                        case REMOVE_ENTRY -> synchronizedState = console.removeQueueEntry(
                                packet.entryId(), packet.expectedRevision());
                        case CLEAR_UP_NEXT -> synchronizedState = console.clearUpNext(packet.expectedRevision());
                        case SET_MODE -> console.setPlaybackMode(packet.mode());
                    }

                    if (synchronizedState) {
                        ConsoleQueueStatePacket.broadcast(console);
                    } else {
                        ConsoleQueueStatePacket.sendToPlayer(console, context.player());
                    }
                }));
    }

    public static void send(ConsoleQueueCommandPacket packet) {
        ClientPlayNetworking.send(packet);
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }
}
