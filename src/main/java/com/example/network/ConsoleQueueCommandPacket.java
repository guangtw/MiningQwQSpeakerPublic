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
        List<WorldSong> contextSongs) implements CustomPayload {
    public enum Action {
        PLAY_CONTEXT,
        PLAY_NEXT,
        ADD_TO_END,
        MOVE_ENTRY,
        REMOVE_ENTRY,
        CLEAR_UP_NEXT,
        SET_MODE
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

                    boolean synchronizedState = true;
                    switch (packet.action()) {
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
