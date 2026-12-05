package com.example.network;

import com.example.MiningQwQMod;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

/**
 * 停止音箱播放指令（S2C）
 *
 * 服务端在音箱被移除或强制停播时发送，客户端据此停止该位置的播放器。
 */
public record StopSpeakerPacket(BlockPos speakerPos) implements CustomPayload {

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "stop_speaker");
    public static final CustomPayload.Id<StopSpeakerPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, StopSpeakerPacket> CODEC = PacketCodec.of(
            StopSpeakerPacket::write,
            StopSpeakerPacket::read);

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(speakerPos);
    }

    public static StopSpeakerPacket read(PacketByteBuf buf) {
        return new StopSpeakerPacket(buf.readBlockPos());
    }

    public static void register() {
        PayloadTypeRegistry.playS2C().register(PACKET_ID, CODEC);
    }

    public static void sendToNearbyPlayers(ServerWorld world, BlockPos centerPos, BlockPos speakerPos) {
        double radius = 128.0;
        StopSpeakerPacket packet = new StopSpeakerPacket(speakerPos);

        for (ServerPlayerEntity player : world.getPlayers()) {
            if (player.squaredDistanceTo(centerPos.getX() + 0.5, centerPos.getY() + 0.5,
                    centerPos.getZ() + 0.5) <= radius * radius) {
                ServerPlayNetworking.send(player, packet);
            }
        }
    }
}
