package com.example.stagelink;

import com.example.audio.queue.PlaybackMode;
import com.example.block.MusicConsoleBlockEntity;
import com.example.network.SpeakerPlayPacket;
import com.example.util.LoadedWorldAccess;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;

import java.util.*;

import static com.example.stagelink.StageSignal.Kind.*;

/** Server thread only. Authority comes from actual speaker delivery, never a requested position. */
public final class StageDirectory {
    private static final Map<ServerPlayerEntity, Member> members = new HashMap<>();
    private static final Map<UUID, Transfer> transfers = new HashMap<>();
    private static int ticks;

    private static final class Member {
        final Map<BlockPos,BlockPos> stages = new LinkedHashMap<>();
        final Map<BlockPos,String> artwork = new HashMap<>();
        final Map<String,Boolean> allowed = new HashMap<>();
        final StorageDirectory storage = new StorageDirectory();
        boolean joined;
        long nextGrant, nextTest;
        int nextInfo;
        int route, audioPackets;
        final SongRelayWindow songs=new SongRelayWindow();
        int messages;
        int requests;
        int bytes;
        Object world;
    }

    private static final class Transfer {
        final UUID id = UUID.randomUUID();
        final ServerPlayerEntity listener;
        final String uri;
        final long start = System.nanoTime();
        ServerPlayerEntity holder;
        boolean offered, answered, fallback;
        int remaining,sequence;

        Transfer(ServerPlayerEntity listener, String uri) {
            this.listener = listener;
            this.uri = uri;
        }

        boolean involves(ServerPlayerEntity player) { return listener == player || holder == player; }

        void startBackup() {
            if (!canRelay(holder,listener,false)) {
                fail("双方未同时允许服务端中转，可在联机设置中检查");
                return;
            }
            fallback=true;
            send(holder,BAND_SIZE,id,uri);
        }

        void fail(String reason) {
            transfers.remove(id);
            send(listener,ROUTE_NOTICE,id,reason);
            if (holder!=null) send(holder,ROUTE_NOTICE,id,reason);
            end();
        }

        void end() {
            discardPending();
            send(listener,CLOSE,id,uri);
            if (holder != null) send(holder,CLOSE,id,uri);
        }

        void discardPending() {
            var sender=members.get(holder);
            if (sender!=null && fallback) sender.songs.cancel(id);
        }
    }

    static void register() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> StageServices.start(server::execute));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            StageServices.stop();
            MicDirectory.clear();
            ScreeningDirectory.clear();
            ShowDirectory.clear();
            transfers.clear();
            members.clear();
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (++ticks % 5 == 0) MicDirectory.tick();
            if (ticks % 20 != 0) return;
            ScreeningDirectory.tick();
            members.forEach((player, member) -> {
                member.audioPackets = 0;
                member.bytes = member.requests = member.messages = 0;
                refresh(player,member);
            });
            transfers.values().removeIf(t -> {
                Member listener = members.get(t.listener);
                if (listener == null || !listener.allowed.containsKey(t.uri) ||
                        t.holder != null && t.listener.getServerWorld() != t.holder.getServerWorld() ||
                        System.nanoTime() - t.start > (t.holder == null ? 5L : 180L)*1_000_000_000L) {
                    t.end();
                    return true;
                }
                return false;
            });
            // Only drain after all listeners have refreshed their permissions
            // and expired, cross-world or out-of-range transfers are gone.
            members.forEach(StageDirectory::drainSongs);
        });
    }

    public static void delivered(ServerPlayerEntity player, BlockPos console, BlockPos speaker) {
        if (console == null || !ServerPlayNetworking.canSend(player,StageSignal.ID)) return;
        Member m = members.computeIfAbsent(player, ignored -> new Member());
        if (m.world != player.getServerWorld()) resetWorld(player,m);
        if (m.stages.size() < 32 || m.stages.containsKey(console)) m.stages.put(console,speaker);
    }

    private static void resetWorld(ServerPlayerEntity p, Member m) {
        m.world = p.getServerWorld();
        m.stages.clear();
        m.allowed.clear();
        m.artwork.clear();
    }

    private static void refresh(ServerPlayerEntity p, Member m) {
        if (p.getServerWorld() != m.world) resetWorld(p,m);
        Map<String,Boolean> next = new HashMap<>();
        m.stages.entrySet().removeIf(entry -> {
            if (!(LoadedWorldAccess.getBlockEntity(p.getServerWorld(),entry.getKey()) instanceof MusicConsoleBlockEntity c)
                    || !c.isPlaying()) return true;
            if (!SpeakerPlayPacket.isWithinDeliveryRadius(p,entry.getValue())) {
                var nearby = c.speakerLandmarks().stream().filter(pos -> SpeakerPlayPacket.isWithinDeliveryRadius(p,pos)).findFirst();
                if (nearby.isEmpty()) return true;
                entry.setValue(nearby.get());
            }
            if (Asset.valid(c.getSourceUrl())) next.put(c.getSourceUrl(),true);
            var queue = c.getPlayQueue();
            int index = c.getCurrentQueueIndex() + 1;
            var playing=index>0 && index<=queue.size() ? c.getSongInfo(queue.get(index-1)) : null;
            String art=playing!=null && playing.albumPic!=null && playing.albumPic.length()<=2048 ? playing.albumPic : "";
            if (!art.equals(m.artwork.put(entry.getKey(),art)) &&
                    ServerPlayNetworking.canSend(p,com.example.network.StageArtPacket.ID))
                ServerPlayNetworking.send(p,new com.example.network.StageArtPacket(entry.getKey(),art));
            if (index == queue.size() && c.getPlaybackMode() == PlaybackMode.REPEAT_ALL) index = 0;
            if (index >= 0 && index < queue.size() && c.getPlaybackMode() != PlaybackMode.REPEAT_ONE) {
                var song = c.getSongInfo(queue.get(index));
                if (song != null && Asset.valid(song.playUrl)) next.putIfAbsent(song.playUrl,false);
            }
            return false;
        });
        m.artwork.keySet().removeIf(pos -> {
            if (m.stages.containsKey(pos)) return false;
            if (ServerPlayNetworking.canSend(p,com.example.network.StageArtPacket.ID))
                ServerPlayNetworking.send(p,new com.example.network.StageArtPacket(pos,""));
            return true;
        });
        next.forEach((uri,playing) -> {
            if (!playing.equals(m.allowed.get(uri)) || ticks % 160 == 0)
                send(p,playing ? CURRENT : NEXT,new UUID(0,0),uri);
        });
        m.allowed.clear();
        m.allowed.putAll(next);
    }

    public static void imported(ServerPlayerEntity player,String url) {
        if (Asset.valid(url)) members.computeIfAbsent(player, ignored -> new Member()).storage.added(new Asset(url));
    }

    public static void disconnect(Object player) {
        MicDirectory.disconnect(player);
        ScreeningDirectory.disconnect(player);
        Member previous=members.remove(player);
        if (previous!=null) previous.storage.clear();
        transfers.values().removeIf(t -> {
            if (t.listener != player && t.holder != player) return false;
            t.discardPending();
            if (t.listener != player) send(t.listener,CLOSE,t.id,t.uri);
            if (t.holder != null && t.holder != player) send(t.holder,CLOSE,t.id,t.uri);
            return true;
        });
    }

    private static void send(ServerPlayerEntity player, StageSignal.Kind kind, UUID id, String body) {
        if (ServerPlayNetworking.canSend(player,StageSignal.ID))
            ServerPlayNetworking.send(player,new StageSignal(kind,id,body));
    }

    private static long active(ServerPlayerEntity player) {
        return transfers.values().stream().filter(t -> t.involves(player)).count();
    }

    private static int route(ServerPlayerEntity player,boolean voice) {
        var services=StageServices.get();
        var member=members.get(player);
        if (member==null || services==null || (voice ? services.voice : services.music).hourlyMiB==0 ||
                !ServerPlayNetworking.canSend(player,StageParcel.ID)) return 0;
        return member.route;
    }

    static boolean requiresRelay(ServerPlayerEntity a,ServerPlayerEntity b,boolean voice) {
        return route(a,voice)==2 || route(b,voice)==2;
    }

    static boolean canRelay(ServerPlayerEntity a,ServerPlayerEntity b,boolean voice) {
        return route(a,voice)!=0 && route(b,voice)!=0;
    }

    private static boolean authorized(ServerPlayerEntity holder,Member sender,Transfer t) {
        var listener=members.get(t.listener);
        return sender.joined && listener!=null && listener.joined && listener.allowed.containsKey(t.uri)
                && holder.getServerWorld()==t.listener.getServerWorld() && listener.world==t.listener.getServerWorld()
                && canRelay(holder,t.listener,false);
    }

    private static void drainSongs(ServerPlayerEntity holder,Member sender) {
        sender.songs.reset();
        StageParcel data;
        while ((data=sender.songs.poll())!=null) {
            var t=transfers.get(data.session());
            if (t==null || holder!=t.holder || !t.fallback) continue;
            if (authorized(holder,sender,t)) ServerPlayNetworking.send(t.listener,data);
            else t.fail("中转已取消，未写入缓存");
        }
    }

    static void fragment(ServerPlayerEntity p,StageParcel data) {
        var m=members.get(p);
        if (m==null || m.route==0) return;
        if (data.voice()) {
            MicDirectory.fragment(p,data,++m.audioPackets>512);
            return;
        }
        var t=transfers.get(data.session());
        if (t==null || p!=t.holder || !t.fallback) return;
        if (!authorized(p,m,t) || data.index()!=t.sequence
                || data.data().length!=Math.min(t.remaining,RelayBudget.BLOCK)) {
            t.fail("中转已取消，未写入缓存");
            return;
        }
        t.sequence++;
        t.remaining-=data.data().length;
        switch (m.songs.admit(data)) {
            case SEND -> ServerPlayNetworking.send(t.listener,data);
            case HELD -> { } // Counts against the next interval when drained.
            case REJECT -> t.fail("中转过快，已取消本次接收");
        }
    }

    private static void describe(ServerPlayerEntity p, UUID id) {
        var services = StageServices.get();
        int capacity = services == null || services.relay == null ? 0 : services.relay.capacity;
        String ice = services==null || services.ice==null ? "" : String.join(",",services.ice.urls);
        String limits=services==null ? "0|0|0" : services.music.songMiB+"|"+services.music.hourlyMiB+"|"+services.voice.hourlyMiB;
        send(p,LINK_INFO,id,capacity+"|"+ice+"|"+StorageDirectory.info(p)+"|"+limits+"|"+(StorageDirectory.operator(p)?1:0));
    }

    static void refreshServices(StageSetup.Slot slot) {
        if (slot==StageSetup.Slot.RELAY) ScreeningDirectory.relayChanged();
        members.forEach((player,member)->{
            if (slot==StageSetup.Slot.STORAGE) member.storage.clear();
            if (slot==StageSetup.Slot.ICE) member.nextGrant=0;
            describe(player,new UUID(0,0));
        });
    }

    private static void testStorage(ServerPlayerEntity p,Member m,StageSignal request) {
        if (!"storage".equals(request.body()) || !StorageDirectory.operator(p)) return;
        var services=StageServices.get();
        var store=services==null ? null : services.storage;
        if (store==null) { send(p,LINK_TEST,request.session(),"off"); return; }
        long now=System.nanoTime();
        if (now<m.nextTest && m.nextTest!=0) { send(p,LINK_TEST,request.session(),"wait"); return; }
        m.nextTest=now+20_000_000_000L;
        StageServices.IO.execute(()->{
            String result=store.probe();
            if (StageServices.get()!=services) return;
            services.main.execute(()->{
                if (members.get(p)==m && services==StageServices.get() && StorageDirectory.operator(p))
                    send(p,LINK_TEST,request.session(),services.storage==store ? result : "changed");
            });
        });
    }

    static void receive(ServerPlayerEntity p, StageSignal msg) {
        Member m = members.computeIfAbsent(p, ignored -> new Member());
        if (msg.kind() == LEAVE) {
            // Music sharing has independent consent from live microphones and screenings.
            m.joined = false;
            m.storage.clear();
            transfers.values().removeIf(t -> {
                if (!t.involves(p)) return false;
                t.end();
                return true;
            });
            return;
        }
        if (++m.messages > 40 || (m.bytes += msg.body().length()) > 98304) return;
        if (msg.kind() == LINK_INFO) {
            if (ticks<m.nextInfo) return;
            m.nextInfo=ticks+40;
            describe(p,msg.session());
            return;
        }
        if (msg.kind()==LINK_TEST) { testStorage(p,m,msg); return; }
        if (msg.kind()==LINK_ROUTE && msg.body().matches("[0-2]")) {
            int selection=msg.body().charAt(0)-'0';
            if (selection==m.route) return;
            m.route=selection;
            transfers.values().removeIf(t->{
                if (!t.involves(p) || selection==1 || selection==0 && !t.fallback || selection==2 && t.fallback) return false;
                t.end();
                return true;
            });
            MicDirectory.routeChanged(p,selection);
            return;
        }
        if (msg.kind().storage()) {
            if (msg.kind()==STORE_GET && ++m.requests>4) return;
            m.storage.receive(p,msg,m.joined && m.allowed.containsKey(msg.body()),reply->{
                if (members.get(p)==m) send(p,reply.kind(),reply.session(),reply.body());
            });
            return;
        }
        if (msg.kind()==LINK_ICE) {
            var services=StageServices.get();
            long now=System.nanoTime();
            if (services==null || services.ice==null || m.nextGrant!=0 && m.nextGrant>now) return;
            m.nextGrant=now+15_000_000_000L;
            services.ice.request(p.getUuid(),reply->{
                if (members.get(p)==m) send(p,LINK_ICE,msg.session(),reply);
            });
            return;
        }
        if (msg.kind() == SHOW_REQUEST) { ShowDirectory.receive(p,msg); return; }
        if (msg.kind().screening()) { ScreeningDirectory.receive(p,msg); return; }
        if (msg.kind().voice()) { MicDirectory.receive(p,msg); return; }
        if (msg.kind() == PING) {
            send(p,PONG,msg.session(),Long.toString(System.currentTimeMillis()));
            return;
        }
        if (msg.kind() == JOIN) {
            m.joined = true;
            return;
        }
        if (!m.joined) return;
        if (msg.kind() == WANT) {
            if (++m.requests > 4 || !m.allowed.containsKey(msg.body()) || active(p) >= 4 ||
                    transfers.size() >= 128 || transfers.values().stream().anyMatch(t ->
                    t.listener == p && t.uri.equals(msg.body()))) return;
            Transfer t = new Transfer(p,msg.body());
            transfers.put(t.id,t);
            members.forEach((other, member) -> {
                if (other != p && member.joined && other.getServerWorld() == p.getServerWorld() && active(other) < 4)
                    send(other,QUERY,t.id,t.uri);
            });
            return;
        }
        Transfer t = transfers.get(msg.session());
        if (t == null || p.getServerWorld() != t.listener.getServerWorld()) return;
        switch (msg.kind()) {
            case HAVE -> {
                if (p == t.listener || t.holder != null || active(p) >= 4 || !msg.body().equals(t.uri)) return;
                if (requiresRelay(p,t.listener,false) && !canRelay(p,t.listener,false)) return;
                t.holder = p;
                if (requiresRelay(p,t.listener,false)) { t.startBackup(); return; }
                send(t.listener,RECEIVE,t.id,t.uri);
                send(p,SEND,t.id,t.uri);
            }
            case BACKUP -> {
                if (!t.fallback && t.holder!=null && t.involves(p)) t.startBackup();
            }
            case BAND_SIZE -> {
                if (t.holder!=p || !t.fallback || t.sequence!=0 || t.remaining!=0 || !msg.body().matches("[1-9][0-9]{1,7}")) return;
                int size=Integer.parseInt(msg.body());
                if (!canRelay(p,t.listener,false) || !StageServices.get().music.song(size,System.nanoTime())) {
                    t.fail("超过单曲大小或本小时额度，未开始中转");
                    return;
                }
                t.remaining=size;
                send(t.listener,BAND_RECEIVE,t.id,t.uri+"|"+size);
                send(p,BAND_SEND,t.id,Integer.toString(size));
            }
            case OFFER -> {
                if (t.fallback || p != t.holder || t.offered) return;
                t.offered = true;
                send(t.listener,OFFER,t.id,msg.body());
            }
            case ANSWER -> {
                if (t.fallback || p != t.listener || !t.offered || t.answered) return;
                t.answered = true;
                send(t.holder,ANSWER,t.id,msg.body());
            }
            case CLOSE -> {
                if (t.involves(p)) {
                    transfers.remove(t.id);
                    t.end();
                }
            }
            default -> {}
        }
    }
}
