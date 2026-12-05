package com.example.network;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.block.MusicConsoleBlockEntity;
import com.example.screen.MusicConsoleScreenHandler;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerFactory;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

/**
 * 选择遥控目标控制台并打开远程控制界面（C2S）。
 */
public record OpenRemoteConsolePacket(BlockPos consolePos) implements CustomPayload {

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "open_remote_console");
    public static final CustomPayload.Id<OpenRemoteConsolePacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, OpenRemoteConsolePacket> CODEC = PacketCodec.of(
            OpenRemoteConsolePacket::write,
            OpenRemoteConsolePacket::read);

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(consolePos);
    }

    public static OpenRemoteConsolePacket read(PacketByteBuf buf) {
        return new OpenRemoteConsolePacket(buf.readBlockPos());
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);

        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
            context.server().execute(() -> {
                ServerPlayerEntity player = context.player();
                if (!ConsoleAccessControl.hasRemoteControllerInHand(player)) {
                    player.sendMessage(Text.literal("请手持遥控器后再操作"), true);
                    return;
                }

                var world = player.getServerWorld();
                var be = LoadedWorldAccess.getBlockEntity(world, packet.consolePos());
                if (!(be instanceof MusicConsoleBlockEntity console)) {
                    player.sendMessage(Text.literal("目标控制台不可用"), true);
                    return;
                }

                player.openHandledScreen(new RemoteConsoleFactory(console));
            });
        });
    }

    public static void send(BlockPos consolePos) {
        if (consolePos == null) {
            return;
        }
        ClientPlayNetworking.send(new OpenRemoteConsolePacket(consolePos));
    }

    private record RemoteConsoleFactory(MusicConsoleBlockEntity console)
            implements ExtendedScreenHandlerFactory<BlockPos> {

        @Override
        public BlockPos getScreenOpeningData(ServerPlayerEntity player) {
            return console.getPos();
        }

        @Override
        public Text getDisplayName() {
            return Text.literal(console.getConsoleDisplayName());
        }

        @Override
        public ScreenHandler createMenu(int syncId, PlayerInventory inventory, PlayerEntity player) {
            return new MusicConsoleScreenHandler(syncId, inventory, console, true);
        }
    }
}
