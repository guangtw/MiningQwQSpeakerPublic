package com.example.network;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.audio.ConcertAudioManager;
import com.example.audio.SpeakerConsoleBinder;
import com.example.block.MusicConsoleBlockEntity;
import com.example.block.WebScreenBlockEntity;
import com.example.screen.ScreenDisplayMode;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * 键盘 / 滚轮 输入分发：客户端控制台 GUI 在"键盘接管"模式下捕获输入 → C2S 给服务端 → 服务端广播
 * 给"origin 屏幕所在维度"内的玩家 → 各客户端的 origin 屏幕本地注入 JS 执行。
 *
 * 由于浏览器实例只存在于看到该屏幕的玩家客户端上，所有客户端都要执行（命中 origin 的那个客户端
 * 才真正会执行；其他客户端 getOrCreateBrowser 不在范围内不会创建）。这样不需要额外的"origin 客户端"
 * 标识——通过 BlockEntity 的存在性自动收敛。
 *
 * 节流：服务端把同一玩家、同一 origin、同一 kind 的间隔放宽到 30ms 以避免狂刷。
 */
public record ScreenInputPacket(BlockPos screenOriginPos, Kind kind, String payload, double scrollAmount)
        implements CustomPayload {

    public enum Kind {
        TEXT,
        KEY,
        SCROLL
    }

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "screen_input");
    public static final CustomPayload.Id<ScreenInputPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, ScreenInputPacket> CODEC = PacketCodec.of(
            ScreenInputPacket::write,
            ScreenInputPacket::read);

    private static final long PER_PLAYER_THROTTLE_MS = 30L;
    private static final java.util.Map<java.util.UUID, Long> LAST_SENT_AT = new java.util.HashMap<>();

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(screenOriginPos);
        buf.writeEnumConstant(kind);
        buf.writeString(payload != null ? payload : "");
        buf.writeDouble(scrollAmount);
    }

    public static ScreenInputPacket read(PacketByteBuf buf) {
        return new ScreenInputPacket(
                buf.readBlockPos(),
                buf.readEnumConstant(Kind.class),
                buf.readString(64),
                buf.readDouble());
    }

    static void forget(java.util.UUID player) {
        if (player == null) LAST_SENT_AT.clear();
        else LAST_SENT_AT.remove(player);
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);
        PayloadTypeRegistry.playS2C().register(PACKET_ID, CODEC);

        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
            BlockPos originPos = packet.screenOriginPos();
            if (originPos == null) {
                return;
            }
            ServerPlayerEntity sender = context.player();

            context.server().execute(() -> {
                if (!sender.getAbilities().allowModifyWorld) return;
                long now = System.currentTimeMillis();
                Long last = LAST_SENT_AT.get(sender.getUuid());
                if (last != null && now - last < PER_PLAYER_THROTTLE_MS) {
                    return;
                }
                LAST_SENT_AT.put(sender.getUuid(), now);

                World world = sender.getServerWorld();
                if (world == null) {
                    return;
                }
                BlockEntity be = LoadedWorldAccess.getBlockEntity(world, originPos);
                if (!(be instanceof WebScreenBlockEntity screen) || screen.isRemoved()) {
                    return;
                }
                if (!screen.isClusterOrigin()) {
                    return;
                }
                if (screen.getDisplayMode() != ScreenDisplayMode.CONCERT) {
                    return;
                }

                // 控制台权限 + 距离校验（兼用 ConsoleAccessControl 模式：只允许当前控制
                // 台范围内的玩家发出输入）。
                if (!isPlayerWithinSomeConsoleControlling(world, sender, screen)) {
                    return;
                }

                // 广播给同维度所有玩家：他们各自客户端如果碰巧加载了 origin 方块就会执行 JS。
                for (ServerPlayerEntity p : sender.getServer().getPlayerManager().getPlayerList()) {
                    if (p.getServerWorld() != world) {
                        continue;
                    }
                    if (p.squaredDistanceTo(originPos.getX() + 0.5, originPos.getY() + 0.5,
                            originPos.getZ() + 0.5) > 192.0 * 192.0) {
                        continue;
                    }
                    ServerPlayNetworking.send(p, packet);
                }
            });
        });
    }

    @Environment(EnvType.CLIENT)
    public static void registerClientHandler() {
        ClientHandler.register();
    }

    @Environment(EnvType.CLIENT)
    public static void send(BlockPos originPos, Kind kind, String payload, double scrollAmount) {
        ClientHandler.send(originPos, kind, payload, scrollAmount);
    }

    // Keep the receiver's synthetic lambda methods out of the common packet class.
    @Environment(EnvType.CLIENT)
    private static final class ClientHandler {
        private static void register() {
            ClientPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
                context.client().execute(() -> {
                    if (context.client().world == null) {
                        return;
                    }
                    BlockEntity be = LoadedWorldAccess.getBlockEntity(
                            context.client().world, packet.screenOriginPos());
                    if (!(be instanceof WebScreenBlockEntity screen)) {
                        return;
                    }
                    if (!screen.isClusterOrigin()) {
                        return;
                    }

                    switch (packet.kind()) {
                        case TEXT -> screen.clientHandleKeyboardText(packet.payload());
                        case KEY -> screen.clientHandleSpecialKey(packet.payload());
                        case SCROLL -> screen.clientHandleScroll(packet.scrollAmount());
                    }
                });
            });
        }

        private static void send(BlockPos originPos, Kind kind, String payload, double scrollAmount) {
            if (originPos == null || kind == null) {
                return;
            }
            ClientPlayNetworking.send(new ScreenInputPacket(originPos, kind, payload != null ? payload : "", scrollAmount));
        }
    }

    private static boolean isPlayerWithinSomeConsoleControlling(World world, ServerPlayerEntity player,
            WebScreenBlockEntity screen) {
        BlockPos screenPos = screen.getPos();
        java.util.List<MusicConsoleBlockEntity> consoles = ConcertAudioManager.getLoadedConsoles(world);
        java.util.List<SpeakerConsoleBinder.Candidate> candidates = new java.util.ArrayList<>();
        for (MusicConsoleBlockEntity console : consoles) {
            if (console == null || console.isRemoved()) {
                continue;
            }
            candidates.add(new SpeakerConsoleBinder.Candidate(
                    console.getPos(), console.binderPlacementOrder()));
        }
        BlockPos ownerPos = SpeakerConsoleBinder.pickNearest(screenPos, candidates);
        if (ownerPos == null) {
            return screen.stageOwner()==null && player.getAbilities().allowModifyWorld &&
                    player.squaredDistanceTo(screenPos.getX()+.5,screenPos.getY()+.5,screenPos.getZ()+.5)<=64;
        }
        MusicConsoleBlockEntity owner = LoadedWorldAccess.getBlockEntity(
                world, ownerPos, MusicConsoleBlockEntity.class);
        return owner != null && ConsoleAccessControl.canControlConsole(player, owner);
    }
}
