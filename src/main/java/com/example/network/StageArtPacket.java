package com.example.network;

import com.example.MiningQwQMod;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

/** Current cover URL only. No color packet per frame or per fixture. */
public record StageArtPacket(BlockPos console,String url) implements CustomPayload {
    public StageArtPacket {
        url = com.example.data.CatalogFields.url(url,2048);
    }
    public static final Id<StageArtPacket> ID=new Id<>(Identifier.of(MiningQwQMod.MOD_ID,"stage_art"));
    @Override public Id<? extends CustomPayload> getId() { return ID; }
    private void write(PacketByteBuf buffer) {
        buffer.writeBlockPos(console);
        buffer.writeString(url,2048);
    }
    public static void register() {
        PayloadTypeRegistry.playS2C().register(ID,PacketCodec.of(StageArtPacket::write,
                buf -> new StageArtPacket(buf.readBlockPos(),buf.readString(2048))));
    }
}
