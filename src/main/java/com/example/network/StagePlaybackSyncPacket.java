package com.example.network;

import com.example.MiningQwQMod;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

/**
 * 舞台网页播放时钟（S2C）。C2S 上报见 {@link StagePlaybackReportPacket}。
 */
public record StagePlaybackSyncPacket(
        BlockPos consolePos,
        String url,
        boolean playing,
        double positionSec,
        long reportedAtMs) implements CustomPayload {

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "stage_playback_sync");
    public static final CustomPayload.Id<StagePlaybackSyncPacket> PACKET_ID = new CustomPayload.Id<>(ID);
    public static final PacketCodec<PacketByteBuf, StagePlaybackSyncPacket> CODEC = PacketCodec.of(
            StagePlaybackSyncPacket::write,
            StagePlaybackSyncPacket::read);

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
        String safe = url != null ? url : "";
        if (safe.length() > 2048) {
            safe = safe.substring(0, 2048);
        }
        buf.writeString(safe);
        buf.writeBoolean(playing);
        buf.writeDouble(positionSec);
        buf.writeLong(reportedAtMs);
    }

    public static StagePlaybackSyncPacket read(PacketByteBuf buf) {
        return new StagePlaybackSyncPacket(
                buf.readBlockPos(),
                buf.readString(),
                buf.readBoolean(),
                buf.readDouble(),
                buf.readLong());
    }

    public static void register() {
        PayloadTypeRegistry.playS2C().register(PACKET_ID, CODEC);
    }

    public static void broadcast(ServerWorld world, StagePlaybackSyncPacket packet) {
        if (world == null || packet == null) {
            return;
        }
        for (ServerPlayerEntity player : PlayerLookup.world(world)) {
            ServerPlayNetworking.send(player, packet);
        }
    }

    public static void sendToPlayer(ServerPlayerEntity player, StagePlaybackSyncPacket packet) {
        if (player == null || packet == null) {
            return;
        }
        ServerPlayNetworking.send(player, packet);
    }
}
