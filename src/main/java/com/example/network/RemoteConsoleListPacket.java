package com.example.network;

import com.example.MiningQwQMod;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.List;

/**
 * 遥控器控制台列表（S2C）。
 */
public record RemoteConsoleListPacket(List<ConsoleEntry> consoles) implements CustomPayload {

    public record ConsoleEntry(BlockPos pos, String name) {
    }

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "remote_console_list");
    public static final CustomPayload.Id<RemoteConsoleListPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, RemoteConsoleListPacket> CODEC = PacketCodec.of(
            RemoteConsoleListPacket::write,
            RemoteConsoleListPacket::read);

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public void write(PacketByteBuf buf) {
        buf.writeInt(consoles.size());
        for (ConsoleEntry entry : consoles) {
            buf.writeBlockPos(entry.pos());
            buf.writeString(entry.name() != null ? entry.name() : "");
        }
    }

    public static RemoteConsoleListPacket read(PacketByteBuf buf) {
        int size = buf.readInt();
        List<ConsoleEntry> entries = new ArrayList<>(Math.max(0, size));
        for (int i = 0; i < size; i++) {
            entries.add(new ConsoleEntry(buf.readBlockPos(), buf.readString()));
        }
        return new RemoteConsoleListPacket(entries);
    }

    public static void register() {
        PayloadTypeRegistry.playS2C().register(PACKET_ID, CODEC);
    }

    public static void sendToPlayer(ServerPlayerEntity player, List<ConsoleEntry> entries) {
        if (player == null) {
            return;
        }
        ServerPlayNetworking.send(player, new RemoteConsoleListPacket(entries != null ? entries : List.of()));
    }
}
