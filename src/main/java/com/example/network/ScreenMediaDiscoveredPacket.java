package com.example.network;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import com.example.audio.ConcertAudioManager;
import com.example.audio.SpeakerConsoleBinder;
import com.example.audio.StageAudioResolver;
import com.example.block.MusicConsoleBlockEntity;
import com.example.block.WebScreenBlockEntity;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.HashMap;
import java.util.Map;

/**
 * C2S：客户端探针在屏幕 origin 上发现了媒体直链 URL，主动上报。
 *
 * 服务端在收到时若控制台未手填 stageAudioUrl，则采用 discoveredUrl；并按"每 origin 1s"节流去重，
 * 避免高频探针刷屏。
 */
public record ScreenMediaDiscoveredPacket(BlockPos screenOriginPos, String discoveredUrl)
        implements CustomPayload {

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "screen_media_discovered");
    public static final CustomPayload.Id<ScreenMediaDiscoveredPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, ScreenMediaDiscoveredPacket> CODEC = PacketCodec.of(
            ScreenMediaDiscoveredPacket::write,
            ScreenMediaDiscoveredPacket::read);

    private static final long PER_ORIGIN_THROTTLE_MS = 1000L;
    private static final int MAX_URL_LEN = 2048;
    private record Location(Object dimension, BlockPos pos) {}
    private static final java.util.LinkedHashMap<Location, ThrottleEntry> THROTTLE = new java.util.LinkedHashMap<>();

    static void reset() { THROTTLE.clear(); }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public void write(PacketByteBuf buf) {
        buf.writeBlockPos(screenOriginPos);
        String safe = discoveredUrl != null ? discoveredUrl : "";
        if (safe.length() > MAX_URL_LEN) {
            safe = "";
        }
        buf.writeString(safe);
    }

    public static ScreenMediaDiscoveredPacket read(PacketByteBuf buf) {
        return new ScreenMediaDiscoveredPacket(buf.readBlockPos(), buf.readString(MAX_URL_LEN));
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);

        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
            BlockPos originPos = packet.screenOriginPos();
            String url = packet.discoveredUrl();
            if (originPos == null || url == null || url.isBlank()) {
                return;
            }
            if (url.length() > MAX_URL_LEN) {
                return;
            }
            if (!StageAudioResolver.looksLikeMediaUrl(url)) {
                return;
            }

            context.server().execute(() -> {
                World world = context.player().getServerWorld();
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

                MusicConsoleBlockEntity console = findOwningConsole(screen);
                if (console == null) {
                    return;
                }

                if (!ConsoleAccessControl.canControlConsole(context.player(), console)
                        || context.player().squaredDistanceTo(originPos.getX()+0.5, originPos.getY()+0.5, originPos.getZ()+0.5) > 96*96
                        || com.example.util.SafeUrlPolicy.external(url) == null
                        || !ConsoleAccessControl.allow(context.player(), "media", 250)) return;
                var location = new Location(world.getRegistryKey(), originPos);
                long now = System.currentTimeMillis();
                var old = THROTTLE.get(location);
                if (old != null && now - old.lastAtMs < PER_ORIGIN_THROTTLE_MS) return;
                if (THROTTLE.size() >= 512) THROTTLE.pollFirstEntry();
                THROTTLE.put(location, new ThrottleEntry(url, now));
                console.onScreenMediaDiscovered(originPos, url);
            });
        });
    }

    public static void send(BlockPos originPos, String url) {
        if (originPos == null || url == null || url.isBlank()) {
            return;
        }
        ClientPlayNetworking.send(new ScreenMediaDiscoveredPacket(originPos, url));
    }

    static MusicConsoleBlockEntity findOwningConsole(WebScreenBlockEntity screen) {
        World world = screen.getWorld();
        if (world == null) {
            return null;
        }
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
            return null;
        }
        return LoadedWorldAccess.getBlockEntity(world, ownerPos, MusicConsoleBlockEntity.class);
    }

    private static final class ThrottleEntry {
        final String lastUrl;
        final long lastAtMs;

        ThrottleEntry(String lastUrl, long lastAtMs) {
            this.lastUrl = lastUrl;
            this.lastAtMs = lastAtMs;
        }
    }
}
