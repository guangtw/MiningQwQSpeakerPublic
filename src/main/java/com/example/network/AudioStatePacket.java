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
 * 音频状态同步包（S2C）
 *
 * 统一时间轴同步：所有客户端基于同一 startTime 对齐。
 */
public record AudioStatePacket(
        BlockPos consolePos,
        String audioSource,
        String sourceUrl,
        long startTime,
        int totalDuration,
        int progress,
        long serverTimestamp,
        State state) implements CustomPayload {

    public AudioStatePacket {
        if (!"local".equalsIgnoreCase(audioSource)) sourceUrl = com.example.data.CatalogFields.playback(sourceUrl);
    }

    public enum State {
        PLAYING,
        PAUSED,
        STOPPED,
        LOADING
    }

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "audio_state");
    public static final CustomPayload.Id<AudioStatePacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, AudioStatePacket> CODEC = PacketCodec.of(
            AudioStatePacket::write,
            AudioStatePacket::read);

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
        buf.writeString(audioSource);
        buf.writeString(sourceUrl);
        buf.writeLong(startTime);
        buf.writeInt(totalDuration);
        buf.writeInt(progress);
        buf.writeLong(serverTimestamp);
        buf.writeEnumConstant(state);
    }

    public static AudioStatePacket read(PacketByteBuf buf) {
        return new AudioStatePacket(
                buf.readBlockPos(),
                buf.readString(),
                buf.readString(),
                buf.readLong(),
                buf.readInt(),
                buf.readInt(),
                buf.readLong(),
                buf.readEnumConstant(State.class));
    }

    public static void register() {
        PayloadTypeRegistry.playS2C().register(PACKET_ID, CODEC);
    }

    public static void broadcastPlaying(ServerWorld world, BlockPos consolePos, String source, String url,
            long startTime, int duration, int progress) {
        broadcast(world, new AudioStatePacket(
                consolePos,
                source != null ? source : "",
                url != null ? url : "",
                startTime,
                duration,
                progress,
                System.currentTimeMillis(),
                State.PLAYING));
    }

    public static void broadcastPaused(ServerWorld world, BlockPos consolePos, String source, String url,
            int duration, int progress) {
        broadcast(world, new AudioStatePacket(
                consolePos,
                source != null ? source : "",
                url != null ? url : "",
                0L,
                duration,
                progress,
                System.currentTimeMillis(),
                State.PAUSED));
    }

    public static void broadcastLoading(ServerWorld world, BlockPos consolePos, String songName) {
        broadcast(world, new AudioStatePacket(
                consolePos,
                songName != null ? songName : "",
                "",
                0L,
                0,
                0,
                System.currentTimeMillis(),
                State.LOADING));
    }

    public static void broadcastStopped(ServerWorld world, BlockPos consolePos) {
        broadcast(world, new AudioStatePacket(
                consolePos,
                "",
                "",
                0L,
                0,
                0,
                System.currentTimeMillis(),
                State.STOPPED));
    }

    private static void broadcast(ServerWorld world, AudioStatePacket packet) {
        for (ServerPlayerEntity player : world.getPlayers()) {
            if ("local".equalsIgnoreCase(packet.audioSource()) && (world.getServer().isDedicated()
                    || !world.getServer().isHost(player.getGameProfile()))) continue;
            ServerPlayNetworking.send(player, packet);
        }
    }
}
