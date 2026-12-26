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
 * C2S: request server to import a NetEase playlist from share URL.
 */
public record ImportNeteasePlaylistPacket(BlockPos consolePos, String neteaseShareUrl) implements CustomPayload {

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "import_netease_playlist");
    public static final CustomPayload.Id<ImportNeteasePlaylistPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, ImportNeteasePlaylistPacket> CODEC = PacketCodec.of(
            ImportNeteasePlaylistPacket::write,
            ImportNeteasePlaylistPacket::read);

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
        buf.writeString(allowed(neteaseShareUrl) ? neteaseShareUrl : "");
    }

    public static ImportNeteasePlaylistPacket read(PacketByteBuf buf) {
        return new ImportNeteasePlaylistPacket(buf.readBlockPos(), buf.readString());
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);

        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
            context.server().execute(() -> {
                var world = context.player().getServerWorld();
                var be = LoadedWorldAccess.getBlockEntity(world, packet.consolePos());
                if (!(be instanceof MusicConsoleBlockEntity console)) {
                    return;
                }
                if (!ConsoleAccessControl.canControlConsole(context.player(), console)) {
                    return;
                }

                if (allowed(packet.neteaseShareUrl()))
                    console.importPlaylistFromNeteaseShare(packet.neteaseShareUrl(), context.player());
            });
        });
    }

    static boolean allowed(String url) {
        return com.example.util.MediaReferences.shareable(url) && com.example.util.SafeUrlPolicy.musicLink(url);
    }

    public static void send(BlockPos consolePos, String shareUrl) {
        if (consolePos == null || !allowed(shareUrl)) {
            return;
        }
        ClientPlayNetworking.send(new ImportNeteasePlaylistPacket(consolePos, shareUrl));
    }
}
