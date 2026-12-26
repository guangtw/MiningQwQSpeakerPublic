package com.example.network;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.block.MusicConsoleBlockEntity;
import com.example.client.LiveWebUrlSync;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

/**
 * C2S：导演端上报当前网页播放时钟。服务端写入舞台 URL 并广播给其他玩家。
 */
public record StagePlaybackReportPacket(
        BlockPos consolePos,
        String url,
        boolean playing,
        double positionSec) implements CustomPayload {

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "stage_playback_report");
    public static final CustomPayload.Id<StagePlaybackReportPacket> PACKET_ID = new CustomPayload.Id<>(ID);
    public static final PacketCodec<PacketByteBuf, StagePlaybackReportPacket> CODEC = PacketCodec.of(
            StagePlaybackReportPacket::write,
            StagePlaybackReportPacket::read);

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
    }

    public static StagePlaybackReportPacket read(PacketByteBuf buf) {
        return new StagePlaybackReportPacket(
                buf.readBlockPos(),
                buf.readString(4096),
                buf.readBoolean(),
                buf.readDouble());
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);
        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
            context.server().execute(() -> {
                var player = context.player();
                var world = player.getServerWorld();
                if (packet.consolePos() == null) {
                    return;
                }
                if (player.squaredDistanceTo(
                        packet.consolePos().getX() + 0.5,
                        packet.consolePos().getY() + 0.5,
                        packet.consolePos().getZ() + 0.5) > 96.0D * 96.0D) {
                    return;
                }
                MusicConsoleBlockEntity console = LoadedWorldAccess.getBlockEntity(
                        world, packet.consolePos(), MusicConsoleBlockEntity.class);
                if (!ConsoleAccessControl.canControlConsole(player, console) || !Double.isFinite(packet.positionSec())
                        || !ConsoleAccessControl.allow(player, "clock", 100)) {
                    return;
                }
                String url = LiveWebUrlSync.canonicalWatchPageUrl(packet.url());
                console.acceptStagePlaybackReport(url, packet.playing(), packet.positionSec());
            });
        });
    }

    public static void send(BlockPos consolePos, String url, boolean playing, double positionSec) {
        if (consolePos == null) {
            return;
        }
        ClientPlayNetworking.send(new StagePlaybackReportPacket(
                consolePos, url != null ? url : "", playing, positionSec));
    }
}
