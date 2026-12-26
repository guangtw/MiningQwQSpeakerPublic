package com.example.network;

import com.example.MiningQwQMod;
import com.example.audio.ConcertAudioManager;
import com.example.audio.NeteaseAudioSourceConfig;
import com.example.audio.NeteaseMusicAPI;
import com.example.audio.SharedPlayUrlCache;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 共享播放直链（一人登录 VIP，同场玩家同音质）。
 *
 * C2S：登录客户端取链成功后上报自己的直链；
 * 服务端校验域名白名单 → 缓存（带时效）→ S2C 广播给所有玩家；
 * 其他客户端（含未登录）播放时优先使用共享直链——无需各自登录，
 * 保持联机音质一致性与可玩性。直链为网易 CDN 签名链接（12 分钟时效），
 * 且接收端/服务端均做网易域名白名单校验，不引入任意 URL 下载面。
 */
public record SharedPlayUrlPacket(String songId, String playUrl, String level, int br) implements CustomPayload {

    public static final Identifier ID = Identifier.of(MiningQwQMod.MOD_ID, "shared_play_url");
    public static final CustomPayload.Id<SharedPlayUrlPacket> PACKET_ID = new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, SharedPlayUrlPacket> CODEC = PacketCodec.of(
            SharedPlayUrlPacket::write,
            SharedPlayUrlPacket::read);
    public void write(PacketByteBuf buf) {
        buf.writeString(songId != null ? songId : "");
        buf.writeString(playUrl != null ? playUrl : "");
        buf.writeString(level != null ? level : "");
        buf.writeInt(br);
    }

    public static SharedPlayUrlPacket read(PacketByteBuf buf) {
        return new SharedPlayUrlPacket(buf.readString(64), buf.readString(2048), buf.readString(32), buf.readInt());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return PACKET_ID;
    }

    public static void register() {
        PayloadTypeRegistry.playC2S().register(PACKET_ID, CODEC);
        PayloadTypeRegistry.playS2C().register(PACKET_ID, CODEC);

        // 服务端：接收共享直链 → 域名校验 → 缓存 → 转发给所有玩家
        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
            context.server().execute(() -> {
                if (!packet.songId().matches("[0-9]{1,64}") || !SharedPlayUrlCache.isTrustedShareUrl(packet.playUrl())
                        || !ConsoleAccessControl.allow(context.player(), "share", 250)) return;
                var consoles = ConcertAudioManager.getLoadedConsoles(context.player().getServerWorld());
                if (consoles.stream().noneMatch(c -> !c.isRemoved() && c.getPlayQueue().contains(packet.songId()))) return;
                ConcertAudioManager.acceptSharedPlayUrl(
                            packet.songId(), packet.playUrl(), packet.level(), packet.br(),
                            context.server());
            });
        });

    }

    /** 服务端要求客户端为 song-id 提供账号直链；空 URL 保持现有 codec 兼容。 */
    public static void request(ServerPlayerEntity player, String songId) {
        if (player == null || songId == null || songId.isBlank()) {
            return;
        }
        ServerPlayNetworking.send(player, new SharedPlayUrlPacket(songId.trim(), "", "", 0));
    }

    public static void registerClient() {
        ClientHandler.registerClient();
    }

    public static void share(String songId, String playUrl, String level, int br) {
        ClientHandler.share(songId, playUrl, level, br);
    }

    public static void disconnectClient() {
        ClientHandler.session++;
        ClientHandler.CLIENT_REQUESTS_IN_FLIGHT.clear();
        SharedPlayUrlCache.clear();
    }

    private static final class ClientHandler {
        private static final ThreadLocal<Long> REQUEST_SESSION = new ThreadLocal<>();
        private static volatile long session;
        private static final Set<String> CLIENT_REQUESTS_IN_FLIGHT = ConcurrentHashMap.newKeySet();
        private static final ExecutorService CLIENT_SHARE_EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "MiningQwQ-SharedUrl");
            thread.setDaemon(true);
            return thread;
        });

        public static void registerClient() {
            // 客户端：非空 URL 为共享结果；空 URL 为服务端取链请求。
            try {
                ClientPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) -> {
                    if (packet.playUrl() == null || packet.playUrl().isBlank()) {
                        requestShareFromAccountClient(packet.songId());
                    } else {
                        SharedPlayUrlCache.accept(packet.songId(), packet.playUrl(), packet.level(), packet.br());
                    }
                });
            } catch (Throwable ignored) {
            }
        }

        /** 客户端上报自己的取链结果（供同场玩家共享；域名白名单校验后才发送）。 */
        public static void share(String songId, String playUrl, String level, int br) {
            Long request = REQUEST_SESSION.get();
            if ((request != null && request != session) || songId == null || !songId.matches("[0-9]{1,64}")
                    || level != null && level.length() > 32 || playUrl == null || playUrl.isBlank()) {
                return;
            }
            if (!SharedPlayUrlCache.isTrustedShareUrl(playUrl)) {
                return;
            }
            try {
                ClientPlayNetworking.send(new SharedPlayUrlPacket(songId, playUrl, level, br));
            } catch (Throwable ignored) {
            }
        }

        private static void requestShareFromAccountClient(String songId) {
            if (songId == null || songId.isBlank()) {
                return;
            }
            String key = songId.trim();
            if (!key.matches("[0-9]{1,64}") || CLIENT_REQUESTS_IN_FLIGHT.size() >= 16) return;
            SharedPlayUrlCache.expect(key);

            NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get();
            if (!config.isAccountBridge() || !config.hasCookie() || !CLIENT_REQUESTS_IN_FLIGHT.add(key)) {
                return;
            }

            long ticket = session;
            CLIENT_SHARE_EXECUTOR.execute(() -> {
                try {
                    if (ticket != session) return;
                    REQUEST_SESSION.set(ticket);
                    // EmbeddedNeteaseClient 对 fresh 与账号缓存命中都会调用 share()。
                    NeteaseMusicAPI.resolvePlayUrlByConfiguredMode(key);
                } catch (Throwable t) {
                    MiningQwQMod.LOGGER.warn("[SharedPlayUrl] 账号客户端响应取链请求失败: songId={} reason={}",
                            key, t.getMessage());
                } finally {
                    REQUEST_SESSION.remove();
                    if (ticket == session) CLIENT_REQUESTS_IN_FLIGHT.remove(key);
                }
            });
        }
    }
}
