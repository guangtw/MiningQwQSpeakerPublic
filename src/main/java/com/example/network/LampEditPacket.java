package com.example.network;

import com.example.MiningQwQMod;
import com.example.block.LightCue;
import com.example.block.MusicConsoleBlockEntity;
import com.example.screen.MusicConsoleScreenHandler;
import com.example.util.LoadedWorldAccess;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import java.util.LinkedHashSet;
import java.util.Set;

public record LampEditPacket(BlockPos pos, Set<BlockPos> targets, LightCue.Edit edit, int value) implements CustomPayload {
    public static final Id<LampEditPacket> ID = new Id<>(Identifier.of(MiningQwQMod.MOD_ID, "lamp_edit"));

    public LampEditPacket { targets = java.util.Collections.unmodifiableSet(new LinkedHashSet<>(targets)); }

    void write(PacketByteBuf buf) {
        buf.writeBlockPos(pos);
        buf.writeEnumConstant(edit);
        buf.writeInt(value);
        buf.writeInt(targets.size());
        for (var at : targets) buf.writeBlockPos(at);
    }

    static LampEditPacket read(PacketByteBuf buf) {
        var pos = buf.readBlockPos();
        var edit = buf.readEnumConstant(LightCue.Edit.class);
        int value = buf.readInt(), count = buf.readInt();
        if (count < 0 || count > 512 || count==0 && !scene(edit)) throw new IllegalArgumentException("Invalid selection");
        Set<BlockPos> targets = new LinkedHashSet<>();
        for (int i = 0; i < count; i++) targets.add(buf.readBlockPos());
        return new LampEditPacket(pos, targets, edit, value);
    }

    public static boolean scene(LightCue.Edit action) {
        return action==LightCue.Edit.STORE || action==LightCue.Edit.RECALL || action==LightCue.Edit.DELETE;
    }

    @Override public Id<? extends CustomPayload> getId() { return ID; }
    public void send() { ClientPlayNetworking.send(this); }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(ID, PacketCodec.of(LampEditPacket::write, LampEditPacket::read));
        ServerPlayNetworking.registerGlobalReceiver(ID, (packet, context) -> context.server().execute(() -> {
            var player = context.player();
            if (scene(packet.edit()) && (packet.value()<0 || packet.value()>3)) return;
            if (!(player.currentScreenHandler instanceof MusicConsoleScreenHandler handler)
                    || !packet.pos().equals(handler.getConsolePos()) || !player.getAbilities().allowModifyWorld
                    || !ConsoleAccessControl.allow(player, "lamp:" + packet.edit(), 50)) return;
            if (LoadedWorldAccess.getBlockEntity(player.getWorld(), packet.pos()) instanceof MusicConsoleBlockEntity console
                    && ConsoleAccessControl.canControlConsole(player, console)) {
                var snapshot = StageRigPacket.capture(console,packet);
                for (var observer:player.getServerWorld().getPlayers()) {
                    if (observer.currentScreenHandler instanceof MusicConsoleScreenHandler open
                            && packet.pos().equals(open.getConsolePos()) && ServerPlayNetworking.canSend(observer,StageRigPacket.PACKET_ID))
                        ServerPlayNetworking.send(observer,snapshot);
                }
            }
        }));
    }
}
