package com.example.stagelink;

import com.example.MiningQwQMod;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

import java.util.UUID;

public record StageSignal(Kind kind, UUID session, String body) implements CustomPayload {
    public enum Kind { PING, PONG, JOIN, LEAVE, CURRENT, NEXT, WANT, QUERY, HAVE, SEND, RECEIVE, OFFER, ANSWER, CLOSE,
        MIC_LISTEN, MIC_ARM, MIC_OFF, MIC_LEVEL, MIC_FADER, MIC_TX, MIC_RX, MIC_SDP, MIC_DROP, MIC_ACK, MIC_PANEL, MIC_ROUTE,
        FILM_OPEN, FILM_GRANTED, FILM_LIVE, FILM_INVITE, FILM_JOIN, FILM_PEER, FILM_VIEW, FILM_PATCH,
        FILM_OFFER, FILM_ANSWER, FILM_VIDEO, FILM_DROP, FILM_LEFT, FILM_PULSE, FILM_END, FILM_DENY, SHOW_REQUEST, SHOW_STATE, SHOW_CLOCK, SHOW_ERROR, SHOW_FILM, MIC_SPOT, FILM_RELAY, LINK_INFO, LINK_ICE, STORE_CHECK, STORE_PUT, STORE_DONE, STORE_STATUS, STORE_GET,
        LINK_ROUTE, BACKUP, BAND_SIZE, BAND_SEND, BAND_RECEIVE, MIC_BACKUP, ROUTE_NOTICE, MIC_RACK, LINK_TEST, FILM_RESTART;
        boolean storage() { return ordinal()>=STORE_CHECK.ordinal() && ordinal()<=STORE_GET.ordinal(); }
        public boolean voice() { return this==MIC_RACK || this==MIC_BACKUP || this==MIC_SPOT || ordinal()>=MIC_LISTEN.ordinal() && ordinal()<=MIC_ROUTE.ordinal(); }
        public boolean screening() { return this==FILM_RESTART || this==FILM_RELAY || ordinal()>=FILM_OPEN.ordinal() && ordinal()<=FILM_DENY.ordinal(); }
    }
    public static final Id<StageSignal> ID = new Id<>(Identifier.of(MiningQwQMod.MOD_ID,"stage_link"));
    public static final PacketCodec<PacketByteBuf, StageSignal> CODEC = PacketCodec.of(StageSignal::write, StageSignal::read);

    public StageSignal {
        if (body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 16384)
            throw new IllegalArgumentException("Oversized StageLink message");
    }

    private void write(PacketByteBuf buf) {
        buf.writeEnumConstant(kind);
        buf.writeUuid(session);
        buf.writeString(body,16384);
    }

    private static StageSignal read(PacketByteBuf buf) {
        return new StageSignal(buf.readEnumConstant(Kind.class),buf.readUuid(),buf.readString(16384));
    }

    @Override public Id<? extends CustomPayload> getId() { return ID; }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(ID,CODEC);
        PayloadTypeRegistry.playS2C().register(ID,CODEC);
        ServerPlayNetworking.registerGlobalReceiver(ID,(packet, context) ->
                context.server().execute(() -> StageDirectory.receive(context.player(),packet)));
        StageParcel.register();
        StageDirectory.register();
    }
}