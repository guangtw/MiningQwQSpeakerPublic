package com.example.network;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.block.MusicConsoleBlockEntity;
import com.example.data.WorldMusicLibraryService;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

/** Requests the world-owned library and the selected console's queue. */
public record WorldLibraryRequestPacket(BlockPos consolePos) implements CustomPayload {
    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "world_library_request");
    public static final CustomPayload.Id<WorldLibraryRequestPacket> PACKET_ID = new CustomPayload.Id<>(ID);
    public static final PacketCodec<PacketByteBuf, WorldLibraryRequestPacket> CODEC = PacketCodec.of(
            WorldLibraryRequestPacket::write, WorldLibraryRequestPacket::read);

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
    }

    public static WorldLibraryRequestPacket read(PacketByteBuf buf) {
        return new WorldLibraryRequestPacket(buf.readBlockPos());
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);
        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) ->
                context.server().execute(() -> {
                    if (!ConsoleAccessControl.allow(context.player(), "WorldLibraryRequestPacket", 500)) return;
                var world = context.player().getServerWorld();
                    var blockEntity = LoadedWorldAccess.getBlockEntity(world, packet.consolePos());
                    if (!(blockEntity instanceof MusicConsoleBlockEntity console)
                            || !ConsoleAccessControl.canControlConsole(context.player(), console)) {
                        return;
                    }
                    ServerPlayNetworking.send(context.player(), WorldLibrarySnapshotPacket.fromState(
                            packet.consolePos(), WorldMusicLibraryService.get(world)));
                    ConsoleQueueStatePacket.sendToPlayer(console, context.player());
                }));
    }

    public static void send(BlockPos consolePos) {
        if (consolePos != null) {
            ClientPlayNetworking.send(new WorldLibraryRequestPacket(consolePos));
        }
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }
}
