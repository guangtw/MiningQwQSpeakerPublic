package com.example.network;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.block.MusicConsoleBlockEntity;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

/**
 * 客户端请求控制台歌曲列表（C2S）。
 *
 * 场景：后加入玩家或刚打开 GUI 时，主动拉取服务端权威歌单，避免仅依赖历史广播导致列表为空。
 */
public record RequestSongListPacket(BlockPos consolePos) implements CustomPayload {

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "request_song_list");
    public static final CustomPayload.Id<RequestSongListPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, RequestSongListPacket> CODEC = PacketCodec.of(
            RequestSongListPacket::write,
            RequestSongListPacket::read);

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
    }

    public static RequestSongListPacket read(PacketByteBuf buf) {
        return new RequestSongListPacket(buf.readBlockPos());
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);

        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
            context.server().execute(() -> {
                if (!ConsoleAccessControl.allow(context.player(), "RequestSongListPacket", 500)) return;
                var world = context.player().getServerWorld();
                var be = LoadedWorldAccess.getBlockEntity(world, packet.consolePos());
                if (!(be instanceof MusicConsoleBlockEntity console)) {
                    return;
                }
                if (!ConsoleAccessControl.canControlConsole(context.player(), console)) {
                    return;
                }

                SongListUpdatePacket.sendToPlayer(console, context.player());
            });
        });
    }

    public static void send(BlockPos consolePos) {
        if (consolePos == null) {
            return;
        }
        ClientPlayNetworking.send(new RequestSongListPacket(consolePos));
    }
}
