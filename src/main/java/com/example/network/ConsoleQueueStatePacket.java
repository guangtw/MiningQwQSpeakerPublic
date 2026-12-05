package com.example.network;

import com.example.MiningQwQMod;
import com.example.audio.queue.PlaybackMode;
import com.example.audio.queue.QueueEntry;
import com.example.block.MusicConsoleBlockEntity;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.ArrayList;
import java.util.List;

/** Revisioned queue state for one console. */
public record ConsoleQueueStatePacket(
        BlockPos consolePos,
        long revision,
        PlaybackMode mode,
        long currentEntryId,
        List<QueueEntry> entries) implements CustomPayload {
    public static final int MAX_ENTRIES = 4096;
    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "console_queue_state");
    public static final CustomPayload.Id<ConsoleQueueStatePacket> PACKET_ID = new CustomPayload.Id<>(ID);
    public static final PacketCodec<PacketByteBuf, ConsoleQueueStatePacket> CODEC = PacketCodec.of(
            ConsoleQueueStatePacket::write, ConsoleQueueStatePacket::read);

    public ConsoleQueueStatePacket {
        mode = mode != null ? mode : PlaybackMode.REPEAT_ALL;
        entries = entries == null ? List.of() : List.copyOf(entries.subList(0, Math.min(MAX_ENTRIES, entries.size())));
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
        buf.writeLong(revision);
        buf.writeEnumConstant(mode);
        buf.writeLong(currentEntryId);
        buf.writeInt(entries.size());
        for (QueueEntry entry : entries) {
            buf.writeLong(entry.entryId());
            buf.writeString(entry.songId(), 256);
        }
    }

    public static ConsoleQueueStatePacket read(PacketByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        long revision = buf.readLong();
        PlaybackMode mode = buf.readEnumConstant(PlaybackMode.class);
        long currentEntryId = buf.readLong();
        int count = buf.readInt();
        if (count < 0 || count > MAX_ENTRIES) {
            throw new IllegalArgumentException("Invalid queue size: " + count);
        }
        ArrayList<QueueEntry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            entries.add(new QueueEntry(buf.readLong(), buf.readString(256)));
        }
        return new ConsoleQueueStatePacket(pos, revision, mode, currentEntryId, entries);
    }

    public static void register() {
        PayloadTypeRegistry.playS2C().register(PACKET_ID, CODEC);
    }

    public static ConsoleQueueStatePacket fromConsole(MusicConsoleBlockEntity console) {
        return new ConsoleQueueStatePacket(
                console.getPos(),
                console.getPlaybackQueueRevision(),
                console.getPlaybackMode(),
                console.getCurrentPlaybackQueueEntryId(),
                console.getPlaybackQueueEntries());
    }

    public static void sendToPlayer(MusicConsoleBlockEntity console, ServerPlayerEntity player) {
        ServerPlayNetworking.send(player, fromConsole(console));
    }

    public static void broadcast(MusicConsoleBlockEntity console) {
        if (console.getWorld() == null || console.getWorld().getServer() == null) {
            return;
        }
        ConsoleQueueStatePacket packet = fromConsole(console);
        for (ServerPlayerEntity player : net.fabricmc.fabric.api.networking.v1.PlayerLookup.world(
                (net.minecraft.server.world.ServerWorld) console.getWorld())) {
            ServerPlayNetworking.send(player, packet);
        }
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }
}
