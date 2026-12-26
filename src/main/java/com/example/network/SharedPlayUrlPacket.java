package com.example.network;

import com.example.MiningQwQMod;
import com.example.audio.ConcertAudioManager;
import com.example.audio.NeteaseAudioSourceConfig;
import com.example.audio.NeteaseMusicAPI;
import com.example.audio.SharedPlayUrlCache;
import com.example.audio.PlaybackSharing;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Per-connection, explicitly volunteered account playback links. Only the
 * requested song can leave the lookup worker. Controls use an empty song ID
 * so older implementations ignore them instead of treating them as a song.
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

        ServerPlayNetworking.registerGlobalReceiver(PACKET_ID, (packet, context) ->
                context.server().execute(() -> {
                    var player=context.player();
                    var id=player.getUuid();
                    if (context.server().getPlayerManager().getPlayer(id)!=player) return;
                    if (packet.songId().isEmpty() && packet.playUrl().isEmpty()) {
                        if ("withdraw".equals(packet.level())) {
                            ConcertAudioManager.withdrawSharedPlayUrls(context.server(),id);
                        } else if ("volunteer".equals(packet.level()) && ConsoleAccessControl.allow(player,"share",1000)) {
                            ConcertAudioManager.volunteer(id);
                        }
                        return;
                    }
                    // Only a matching, unexpired server request can be fulfilled.
                    ConcertAudioManager.acceptSharedPlayUrl(context.server(),id,packet);
                }));
    }

    public static SharedPlayUrlPacket waitFor(String song) {
        return new SharedPlayUrlPacket("",song,"wait",0);
    }

    public static SharedPlayUrlPacket forget(String song) {
        return new SharedPlayUrlPacket("",song,"forget",0);
    }

    public static void request(ServerPlayerEntity player, String songId) {
        ServerPlayNetworking.send(player,new SharedPlayUrlPacket(songId,"","",0));
    }

    public static void registerClient() { ClientHandler.registerClient(); }

    /** Called only by the explicit confirmation in the advanced source settings. */
    public static boolean volunteer() { return ClientHandler.volunteer(); }

    public static void disconnectClient() {
        PlaybackSharing.CLIENT.stop(false);
        ClientHandler.WORKER.getQueue().clear();
        SharedPlayUrlCache.clear();
    }

    /** Ordinary playback, searches and cache warmup never originate outbound sharing. */
    public static void share(String songId,String playUrl,String level,int br) {
        var lookup=ClientHandler.ACTIVE.get();
        if (lookup!=null && lookup.ticket.song().equals(songId) && lookup.reply==null
                && PlaybackSharing.CLIENT.current(lookup.ticket,System.currentTimeMillis())
                && level!=null && level.matches("[A-Za-z0-9_-]{0,32}") && br>=0
                && SharedPlayUrlCache.isTrustedShareUrl(playUrl)) {
            lookup.reply=new SharedPlayUrlPacket(songId,playUrl,level,br);
        }
    }

    private static final class ClientHandler {
        private static final class Lookup {
            final PlaybackSharing.Ticket ticket;
            SharedPlayUrlPacket reply;
            Lookup(PlaybackSharing.Ticket ticket) { this.ticket=ticket; }
        }
        private static final ThreadLocal<Lookup> ACTIVE=new ThreadLocal<>();
        private static final ThreadPoolExecutor WORKER=new ThreadPoolExecutor(1,1,30,TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(16),runnable -> {
                    Thread thread=new Thread(runnable,"MiningQwQ-SharedUrl");
                    thread.setDaemon(true);
                    return thread;
                });
        static { WORKER.allowCoreThreadTimeOut(true); }

        private static void registerClient() {
            ClientPlayNetworking.registerGlobalReceiver(PACKET_ID,(packet,context)->{
                if (packet.songId().isEmpty()) {
                    if (!packet.playUrl().matches("[0-9]{1,64}")) return;
                    if ("forget".equals(packet.level())) SharedPlayUrlCache.forget(packet.playUrl());
                    if ("wait".equals(packet.level())) SharedPlayUrlCache.expect(packet.playUrl());
                } else if (packet.playUrl().isEmpty()) {
                    requestShareFromAccountClient(packet.songId());
                } else {
                    SharedPlayUrlCache.accept(packet.songId(),packet.playUrl(),packet.level(),packet.br());
                }
            });
        }

        private static boolean volunteer() {
            var client=net.minecraft.client.MinecraftClient.getInstance();
            var connection=client.getNetworkHandler();
            var config=NeteaseAudioSourceConfig.get();
            if (connection==null || !config.isAccountBridge() || !config.hasCookie()
                    || !ClientPlayNetworking.canSend(PACKET_ID)) return false;
            if (!PlaybackSharing.CLIENT.enable(()->{
                WORKER.getQueue().clear();
                client.execute(()->{
                    if (connection==client.getNetworkHandler() && ClientPlayNetworking.canSend(PACKET_ID))
                        ClientPlayNetworking.send(new SharedPlayUrlPacket("","","withdraw",0));
                });
            })) return false;
            ClientPlayNetworking.send(new SharedPlayUrlPacket("","","volunteer",0));
            return true;
        }

        private static void requestShareFromAccountClient(String key) {
            if (!PlaybackSharing.CLIENT.enabled() || !key.matches("[0-9]{1,64}")) return;
            var client=net.minecraft.client.MinecraftClient.getInstance();
            var connection=client.getNetworkHandler();
            if (connection==null) return;
            var config=NeteaseAudioSourceConfig.get();
            if (!config.isAccountBridge() || !config.hasCookie()) {
                PlaybackSharing.CLIENT.stop(true);
                return;
            }
            var ticket=PlaybackSharing.CLIENT.request(key,System.currentTimeMillis());
            if (ticket==null) return;
            var lookup=new Lookup(ticket);
            try {
                WORKER.execute(()->{
                    if (!PlaybackSharing.CLIENT.current(ticket,System.currentTimeMillis())) return;
                    ACTIVE.set(lookup);
                    try {
                        NeteaseMusicAPI.resolveSharedAccountSong(key,config);
                    } catch (RuntimeException failure) {
                        MiningQwQMod.LOGGER.warn("[SharedPlayUrl] Lookup failed ({})",failure.getClass().getSimpleName());
                    } finally {
                        ACTIVE.remove();
                        client.execute(()->{
                            if (!PlaybackSharing.CLIENT.finish(ticket,System.currentTimeMillis())
                                    || connection!=client.getNetworkHandler() || !ClientPlayNetworking.canSend(PACKET_ID)) return;
                            ClientPlayNetworking.send(lookup.reply!=null ? lookup.reply :
                                    new SharedPlayUrlPacket(key,"","decline",0));
                        });
                    }
                });
            } catch (RejectedExecutionException busy) {
                PlaybackSharing.CLIENT.finish(ticket,System.currentTimeMillis());
            }
        }
    }
}
