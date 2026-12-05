package com.example.network;

import com.example.MiningQwQMod;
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
 * 巨幕歌词状态同步（S2C）。
 * <p>
 * 服务端下发元数据和 LRC 正文；各客户端本地渲染 HTML，不再各自依赖网易云拉词。
 * 客户端接收注册在 {@code ClientModInitializer}，避免专服加载 client 类。
 */
public record StageLyricsSyncPacket(
        BlockPos consolePos,
        String songId,
        String title,
        String artist,
        long positionMs,
        long durationMs,
        boolean playing,
        long syncToken,
        boolean active,
        String lrc,
        String tlyric) implements CustomPayload {

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "stage_lyrics_sync");
    public static final CustomPayload.Id<StageLyricsSyncPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, StageLyricsSyncPacket> CODEC = PacketCodec.of(
            StageLyricsSyncPacket::write,
            StageLyricsSyncPacket::read);

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
        buf.writeString(songId != null ? songId : "");
        buf.writeString(title != null ? title : "");
        buf.writeString(artist != null ? artist : "");
        buf.writeLong(positionMs);
        buf.writeLong(durationMs);
        buf.writeBoolean(playing);
        buf.writeLong(syncToken);
        buf.writeBoolean(active);
        buf.writeString(clipLyric(lrc));
        buf.writeString(clipLyric(tlyric));
    }

    public static StageLyricsSyncPacket read(PacketByteBuf buf) {
        BlockPos consolePos = buf.readBlockPos();
        String songId = buf.readString();
        String title = buf.readString();
        String artist = buf.readString();
        long positionMs = buf.readLong();
        long durationMs = buf.readLong();
        boolean playing = buf.readBoolean();
        long syncToken = buf.readLong();
        boolean active = buf.readBoolean();
        String lrc = buf.isReadable() ? buf.readString() : "";
        String tlyric = buf.isReadable() ? buf.readString() : "";
        return new StageLyricsSyncPacket(
                consolePos, songId, title, artist, positionMs, durationMs,
                playing, syncToken, active, lrc, tlyric);
    }

    public static void register() {
        PayloadTypeRegistry.playS2C().register(PACKET_ID, CODEC);
    }

    public static void broadcast(ServerWorld world, StageLyricsSyncPacket packet) {
        if (world == null || packet == null) {
            return;
        }
        for (ServerPlayerEntity player : PlayerLookup.world(world)) {
            sendToPlayer(player, packet);
        }
    }

    public static void sendToPlayer(ServerPlayerEntity player, StageLyricsSyncPacket packet) {
        if (player == null || packet == null) {
            return;
        }
        ServerPlayNetworking.send(player, packet);
    }

    private static String clipLyric(String text) {
        String safe = text != null ? text : "";
        return safe.length() > 30_000 ? safe.substring(0, 30_000) : safe;
    }
}
