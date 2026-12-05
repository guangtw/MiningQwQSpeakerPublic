package com.example.network;

import com.example.MiningQwQMod;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * S2C packet for playlist import progress and result messages.
 */
public record PlaylistImportProgressPacket(
        BlockPos consolePos,
        String taskId,
        String phase,
        int total,
        int success,
        int failed,
        String currentSong,
        List<String> errors) implements CustomPayload {

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "playlist_import_progress");
    public static final CustomPayload.Id<PlaylistImportProgressPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, PlaylistImportProgressPacket> CODEC = PacketCodec.of(
            PlaylistImportProgressPacket::write,
            PlaylistImportProgressPacket::read);

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
        buf.writeString(taskId != null ? taskId : "");
        buf.writeString(phase != null ? phase : "");
        buf.writeInt(total);
        buf.writeInt(success);
        buf.writeInt(failed);
        buf.writeString(currentSong != null ? currentSong : "");
        buf.writeInt(errors.size());
        for (String error : errors) {
            buf.writeString(error != null ? error : "");
        }
    }

    public static PlaylistImportProgressPacket read(PacketByteBuf buf) {
        BlockPos consolePos = buf.readBlockPos();
        String taskId = buf.readString();
        String phase = buf.readString();
        int total = buf.readInt();
        int success = buf.readInt();
        int failed = buf.readInt();
        String currentSong = buf.readString();
        int errorCount = buf.readInt();
        List<String> errors = new ArrayList<>();
        for (int i = 0; i < errorCount; i++) {
            errors.add(buf.readString());
        }
        return new PlaylistImportProgressPacket(consolePos, taskId, phase, total, success, failed, currentSong, errors);
    }

    public static void register() {
        PayloadTypeRegistry.playS2C().register(PACKET_ID, CODEC);
    }

    public static String createTaskId() {
        return UUID.randomUUID().toString();
    }

    public static void sendToPlayer(ServerPlayerEntity player, PlaylistImportProgressPacket packet) {
        if (player == null || packet == null) {
            return;
        }
        ServerPlayNetworking.send(player, packet);
    }
}
