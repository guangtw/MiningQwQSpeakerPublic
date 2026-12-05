package com.example.network;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.block.WebScreenBlockEntity;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

public record SetWebScreenUrlPacket(BlockPos screenPos, String url) implements CustomPayload {
    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "set_web_screen_url");
    public static final CustomPayload.Id<SetWebScreenUrlPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, SetWebScreenUrlPacket> CODEC = PacketCodec.of(
            SetWebScreenUrlPacket::write,
            SetWebScreenUrlPacket::read);

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(screenPos);
        buf.writeString(url != null ? url : "");
    }

    public static SetWebScreenUrlPacket read(PacketByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        String url = buf.readString(4096);
        return new SetWebScreenUrlPacket(pos, url);
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);

        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
            context.server().execute(() -> {
                var player = context.player();
                var world = player.getServerWorld();

                if (player.squaredDistanceTo(
                        packet.screenPos().getX() + 0.5,
                        packet.screenPos().getY() + 0.5,
                        packet.screenPos().getZ() + 0.5) > 64.0D * 64.0D) {
                    return;
                }

                var blockEntity = LoadedWorldAccess.getBlockEntity(world, packet.screenPos());
                if (!(blockEntity instanceof WebScreenBlockEntity webScreenBlockEntity)) {
                    return;
                }
                if (!webScreenBlockEntity.isClusterOrigin()) {
                    return;
                }

                webScreenBlockEntity.setUrlAndSync(packet.url());
            });
        });
    }

    public static void send(BlockPos screenPos, String url) {
        if (screenPos == null) {
            return;
        }
        ClientPlayNetworking.send(new SetWebScreenUrlPacket(screenPos, url != null ? url : ""));
    }
}
