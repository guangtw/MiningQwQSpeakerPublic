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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 设置主音量的网络包
 * 客户端 -> 服务器
 */
public record SetMasterVolumePacket(BlockPos consolePos, int volume) implements CustomPayload {

    private static final Logger LOGGER = LoggerFactory.getLogger(SetMasterVolumePacket.class);

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "set_master_volume");
    public static final CustomPayload.Id<SetMasterVolumePacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, SetMasterVolumePacket> CODEC = PacketCodec.of(
            SetMasterVolumePacket::write,
            SetMasterVolumePacket::read);

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
        buf.writeInt(volume);
    }

    public static SetMasterVolumePacket read(PacketByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        int volume = buf.readInt();
        return new SetMasterVolumePacket(pos, volume);
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    /**
     * 注册网络包
     */
    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);

        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
            context.server().execute(() -> {
                var world = context.player().getServerWorld();
                var blockEntity = LoadedWorldAccess.getBlockEntity(world, packet.consolePos());
                if (blockEntity == null) {
                    LOGGER.error("[SetMasterVolumePacket] 错误: 指定位置没有BlockEntity: " + packet.consolePos());
                    return;
                }
                if (blockEntity instanceof MusicConsoleBlockEntity console) {
                    if (!ConsoleAccessControl.canControlConsole(context.player(), console)) {
                        LOGGER.error("[SetMasterVolumePacket] 拒绝设置主音量，玩家距离过远: "
                                + context.player().getName().getString());
                        return;
                    }

                    int clamped = Math.max(0, Math.min(100, packet.volume()));
                    if (console.getMasterVolume() == clamped) {
                        return;
                    }

                    console.setMasterVolume(clamped);
                    LOGGER.info("[SetMasterVolumePacket] 主音量已设置为: " + clamped + "%");
                } else {
                    LOGGER.error("[SetMasterVolumePacket] 错误: 指定位置不是MusicConsoleBlockEntity: "
                            + blockEntity.getClass().getName());
                }
            });
        });
    }

    /**
     * 客户端发送音量设置到服务器
     */
    public static void send(BlockPos consolePos, int volume) {
        ClientPlayNetworking.send(new SetMasterVolumePacket(consolePos, volume));
    }
}
