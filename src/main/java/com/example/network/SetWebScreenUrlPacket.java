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

public record SetWebScreenUrlPacket(BlockPos screenPos, String url, boolean toggleMode) implements CustomPayload {
    public SetWebScreenUrlPacket(BlockPos pos,String url) { this(pos,url,false); }
    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "set_web_screen_url");
    public static final CustomPayload.Id<SetWebScreenUrlPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, SetWebScreenUrlPacket> CODEC = PacketCodec.of(
            SetWebScreenUrlPacket::write,
            SetWebScreenUrlPacket::read);

    public void write(PacketByteBuf buf) {
        if (url != null && !url.isEmpty() && com.example.util.SafeUrlPolicy.screen(url,4096,false).isEmpty())
            throw new IllegalArgumentException("Invalid shared media link");
        buf.writeBlockPos(screenPos);
        buf.writeBoolean(toggleMode);
        buf.writeString(url != null ? url : "");
    }

    public static SetWebScreenUrlPacket read(PacketByteBuf buf) {
        BlockPos pos = buf.readBlockPos();
        boolean mode=buf.readBoolean();
        String url = buf.readString(4096);
        return new SetWebScreenUrlPacket(pos, url, mode);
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

                var pos=packet.screenPos();
                java.util.function.Consumer<String> error=msg->player.sendMessage(net.minecraft.text.Text.literal(msg),false);
                var screen=LoadedWorldAccess.getBlockEntity(world,pos,WebScreenBlockEntity.class);
                if (screen==null || !screen.isClusterOrigin()) {error.accept("巨幕已移除或未加载");return;}
                var owner=ScreenMediaDiscoveredPacket.findOwningConsole(screen);
                if (owner==null && screen.stageOwner()!=null && world.isChunkLoaded(screen.stageOwner())
                        && LoadedWorldAccess.getBlockEntity(world,screen.stageOwner())==null) {
                    screen.assignStage(null);
                    screen.setMuteWebAudio(false);
                }
                double range=owner==null ? 8 : 64;
                if (!player.getAbilities().allowModifyWorld ||
                        player.squaredDistanceTo(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5)>range*range ||
                        owner!=null && !ConsoleAccessControl.canControlConsole(player,owner) ||
                        owner==null && screen.stageOwner()!=null) {
                    error.accept("没有操作权限，请靠近巨幕或通过所属控制台操作");return;
                }
                if (!ConsoleAccessControl.allow(player,"screen",200)) return;
                if (packet.toggleMode()) {
                    if (owner!=null) {error.accept("请在所属控制台切换巨幕模式");return;}
                    screen.setDisplayMode(screen.getDisplayMode().allowsInteraction()
                            ? com.example.screen.ScreenDisplayMode.CINEMA : com.example.screen.ScreenDisplayMode.CONCERT);
                } else {
                    String url=packet.url().strip();
                    if (!url.isEmpty() && com.example.util.SafeUrlPolicy.screen(url,4096,false).isEmpty()) {
                        error.accept("仅支持不含授权信息的公开网址");return;
                    }
                    screen.setUrlAndSync(url);
                }
            });
        });
    }

    public static void toggleMode(BlockPos pos) {
        ClientPlayNetworking.send(new SetWebScreenUrlPacket(pos,"",true));
    }

    public static void send(BlockPos screenPos, String url) {
        if (screenPos == null) {
            return;
        }
        String value = url == null ? "" : url.strip();
        String safe = com.example.util.SafeUrlPolicy.screen(value,4096,false);
        if (value.isEmpty() || !safe.isEmpty())
            ClientPlayNetworking.send(new SetWebScreenUrlPacket(screenPos,safe,false));
    }
}
