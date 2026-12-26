package com.example.network;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.block.MusicConsoleBlockEntity;
import com.example.data.WorldMusicLibraryService;
import com.example.data.WorldMusicLibraryState;
import com.example.screen.MusicConsoleScreenHandler;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

/** Mutates the save-wide library. The server remains authoritative. */
public record WorldLibraryCommandPacket(
        BlockPos consolePos,
        Action action,
        long expectedRevision,
        String songId,
        String value,
        boolean enabled) implements CustomPayload {
    public enum Action {
        SET_FAVORITE,
        ADD_TO_LIBRARY,
        REMOVE_SONG,
        RENAME_SONG
    }

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "world_library_command");
    public static final CustomPayload.Id<WorldLibraryCommandPacket> PACKET_ID = new CustomPayload.Id<>(ID);
    public static final PacketCodec<PacketByteBuf, WorldLibraryCommandPacket> CODEC = PacketCodec.of(
            WorldLibraryCommandPacket::write, WorldLibraryCommandPacket::read);

    public WorldLibraryCommandPacket {
        action = action != null ? action : Action.SET_FAVORITE;
        songId = songId == null ? "" : songId.trim();
        value = value == null ? "" : value.trim();
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
        buf.writeEnumConstant(action);
        buf.writeLong(expectedRevision);
        buf.writeString(songId, 256);
        buf.writeString(value, 256);
        buf.writeBoolean(enabled);
    }

    public static WorldLibraryCommandPacket read(PacketByteBuf buf) {
        return new WorldLibraryCommandPacket(
                buf.readBlockPos(),
                buf.readEnumConstant(Action.class),
                buf.readLong(),
                buf.readString(256),
                buf.readString(256),
                buf.readBoolean());
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);
        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) ->
                context.server().execute(() -> handle(packet, context.player())));
    }

    private static void handle(WorldLibraryCommandPacket packet, ServerPlayerEntity player) {
        var world = player.getServerWorld();
        var blockEntity = LoadedWorldAccess.getBlockEntity(world, packet.consolePos());
        if (!(blockEntity instanceof MusicConsoleBlockEntity console)
                || !ConsoleAccessControl.canControlConsole(player, console)) {
            return;
        }

        if (!ConsoleAccessControl.allow(player, "library-edit", 100)) return;
        WorldMusicLibraryState state = WorldMusicLibraryService.get(world);
        if (packet.expectedRevision() >= 0L && packet.expectedRevision() != state.getRevision()) {
            ServerPlayNetworking.send(player, WorldLibrarySnapshotPacket.fromState(packet.consolePos(), state));
            return;
        }

        switch (packet.action()) {
            case SET_FAVORITE -> state.setFavorite(packet.songId(), packet.enabled());
            case ADD_TO_LIBRARY -> state.addToLibrary(packet.songId());
            case REMOVE_SONG -> state.removeSong(packet.songId());
            case RENAME_SONG -> state.renameSong(packet.songId(), packet.value());
        }
        // Other loaded consoles pick up the new revision on their staggered server tick.
        console.refreshFromWorldLibrary();
        broadcastSnapshot(console, state);
    }

    static void broadcastSnapshot(MusicConsoleBlockEntity console, WorldMusicLibraryState state) {
        if (console.getWorld() == null || console.getWorld().getServer() == null) {
            return;
        }
        for (ServerPlayerEntity player : console.getWorld().getServer().getPlayerManager().getPlayerList()) {
            if (player.currentScreenHandler instanceof MusicConsoleScreenHandler handler
                    && handler.getConsolePos() != null) {
                ServerPlayNetworking.send(player,
                        WorldLibrarySnapshotPacket.fromState(handler.getConsolePos(), state));
            }
        }
    }

    public static void send(WorldLibraryCommandPacket packet) {
        ClientPlayNetworking.send(packet);
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }
}
