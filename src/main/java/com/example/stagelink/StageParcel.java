package com.example.stagelink;

import com.example.MiningQwQMod;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

import java.util.UUID;

/** Separate from signaling. A valid transfer or a live microphone lease must already exist. */
record StageParcel(UUID session,boolean voice,int index,byte[] data) implements CustomPayload {
    static final Id<StageParcel> ID=new Id<>(Identifier.of(MiningQwQMod.MOD_ID,"stage_fragment"));
    static final PacketCodec<PacketByteBuf,StageParcel> CODEC=PacketCodec.of(StageParcel::write,StageParcel::read);

    StageParcel {
        if (index<0 || data.length==0 || data.length>(voice?RelayBudget.OPUS:RelayBudget.BLOCK))
            throw new IllegalArgumentException("Invalid StageLink fragment");
    }

    private void write(PacketByteBuf b) {
        b.writeUuid(session);
        b.writeBoolean(voice);
        b.writeVarInt(index);
        b.writeByteArray(data);
    }

    private static StageParcel read(PacketByteBuf b) {
        UUID session=b.readUuid();
        boolean voice=b.readBoolean();
        return new StageParcel(session,voice,b.readVarInt(),b.readByteArray(voice?RelayBudget.OPUS:RelayBudget.BLOCK));
    }

    @Override public Id<? extends CustomPayload> getId() { return ID; }

    static void register() {
        PayloadTypeRegistry.playC2S().register(ID,CODEC);
        PayloadTypeRegistry.playS2C().register(ID,CODEC);
        ServerPlayNetworking.registerGlobalReceiver(ID,(data,ctx) ->
                ctx.server().execute(()->StageDirectory.fragment(ctx.player(),data)));
    }
}
