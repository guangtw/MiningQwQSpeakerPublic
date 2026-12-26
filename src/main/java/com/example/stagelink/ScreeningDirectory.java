package com.example.stagelink;

import com.example.block.MusicConsoleBlockEntity;
import com.example.block.WebScreenBlockEntity;
import com.example.network.ConsoleAccessControl;
import com.example.network.SpeakerPlayPacket;
import com.example.screen.MusicConsoleScreenHandler;
import com.example.util.LoadedWorldAccess;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;

import java.util.*;

import static com.example.stagelink.StageSignal.Kind.*;

/** The server owns seats and physical destinations, but never accepts media or a playback URL. */
public final class ScreeningDirectory {
    private static final Map<UUID, Room> rooms = new LinkedHashMap<>();
    private static final Map<UUID, Seat> seats = new HashMap<>();
    private static int seconds;

    private static final class Seat {
        final Room room;
        final ServerPlayerEntity viewer;
        final UUID key = UUID.randomUUID();
        int heartbeat = seconds;
        boolean offered, answered;
        int nextRestart;
        final int quality;
        BroadcastRelayProvider.Lease voice, picture;
        boolean paused;
        int refreshes;
        Seat(Room room, ServerPlayerEntity viewer, int quality) {
            this.quality = quality;
            this.room = room;
            this.viewer = viewer;
        }
        void subscribe(String data) {
            // Only a current video subscription can ask. Never forward the viewer's
            // payload, identity, or a relay credential to the upstream browser.
            if (Screening.KEYFRAME.equals(data)) {
                if (!paused && quality>0 && picture!=null && refreshes>0) {
                    refreshes--;
                    if (room.keyframes.request(System.nanoTime()))
                        send(room.host,FILM_RELAY,room.id,Screening.KEYFRAME);
                }
                return;
            }
            if (data.length()<3 || data.charAt(1)!='|') return;
            boolean audio = data.startsWith("a|");
            if (audio ? voice!=null || !room.sound : !data.startsWith("v|") || picture!=null || quality==0 || paused) return;
            // A quick off/on can reach us in the same tick. A replacement
            // picture can borrow one interval, repaid before the next one.
            if (!ConsoleAccessControl.allow(viewer,audio?"film-audio":"film-video",250,!audio)) return;
            var type = audio ? BroadcastRelayProvider.Track.AUDIO : BroadcastRelayProvider.Track.VIDEO;
            var lease = room.relay.exchange(room.stream,type,data.substring(2),answer->{
                if (seats.get(key)!=this || !room.valid() || !room.nearby(viewer)) { close("已离开放映范围"); return; }
                if (answer.isEmpty()) { close("network"); return; }
                if (!audio) refreshes=3;
                send(viewer,FILM_RELAY,key,(audio?"a|":"v|")+answer);
            });
            if (lease==null) { close("转播连接忙，请稍后加入"); return; }
            if (audio) voice=lease;
            else picture=lease;
        }
        void video(boolean enabled) {
            if (room.relay==null) {
                send(room.host,FILM_VIDEO,key,enabled?"1":"0");
                return;
            }
            paused=!enabled;
            if (paused && picture!=null) { picture.close(); picture=null; refreshes=0; }
        }
        void close(String reason) {
            if (!seats.remove(key, this)) return;
            if (room.relay == null) send(room.host, FILM_DROP, key, "");
            if (voice!=null) voice.close();
            if (picture!=null) picture.close();
            send(viewer, FILM_LEFT, key, reason);
        }
    }

    private static final class Room {
        final ServerPlayerEntity host;
        final MusicConsoleBlockEntity desk;
        final UUID id = UUID.randomUUID();
        final Set<ServerPlayerEntity> invited = new HashSet<>();
        final int cap;
        int heartbeat = seconds, quality;
        boolean following, published, sound=true;
        final UUID stream = UUID.randomUUID();
        final BroadcastRelayProvider relay;
        final Screening.Keyframes keyframes = new Screening.Keyframes();
        BroadcastRelayProvider.Lease upstream;
        String action = "out";
        Screening.Patch patch;
        String notice = "";

        Room(ServerPlayerEntity host, MusicConsoleBlockEntity desk, int cap) {
            this.host = host;
            this.desk = desk;
            this.cap = cap;
            relay = cap>Screening.CAPACITY ? StageServices.get().relay : null;
        }
        void publish(String request) {
            if (upstream!=null || quality!=0 || relay==null) return;
            upstream = relay.exchange(stream,BroadcastRelayProvider.Track.PUBLISH,request,answer->{
                if (!valid() || rooms.get(id)!=this || answer.isEmpty()) {
                    stop("无法连接转播服务，请检查服主设置或改用好友直连");
                    return;
                }
                published=true;
                send(host,FILM_RELAY,id,answer);
            });
            if (upstream==null) stop("转播服务忙，请稍后重试");
        }
        boolean valid() {
            return seconds - heartbeat <= 12 && !desk.isRemoved() && host.isAlive() && !host.isSpectator()
                    && desk.getWorld() == host.getServerWorld()
                    && LoadedWorldAccess.getBlockEntity(host.getServerWorld(), desk.getPos()) == desk
                    && ConsoleAccessControl.canControlConsole(host,desk);
        }
        int audience() {
            return (int)seats.values().stream().filter(s -> s.room == this && s.viewer != host).count();
        }
        boolean nearby(ServerPlayerEntity player) {
            if (player == host) return true;
            if (player.getServerWorld() != desk.getWorld() || patch == null || !player.isAlive()) return false;
            var pos = player.getBlockPos();
            return pos.getSquaredDistance(desk.getPos()) <= 64 * 64 ||
                    patch.screens().stream().anyMatch(p -> pos.getSquaredDistance(p) <= 64 * 64) ||
                    patch.speakers().stream().anyMatch(p -> SpeakerPlayPacket.isWithinDeliveryRadius(player,p));
        }
        void tick() {
            if (!valid()) { stop("放映已结束或控制权限失效"); return; }
            if (quality == 0) return;
            // Never claim another desk's screens. Unassigned screens are leased for this live session only.
            Set<BlockPos> screens = new LinkedHashSet<>();
            for (var pos : desk.screenLandmarks()) {
                if (screens.size() == Screening.LIMIT) break;
                if (!(LoadedWorldAccess.getBlockEntity(desk.getWorld(),pos) instanceof WebScreenBlockEntity screen)
                        || screen.stageOwner()!=null && !desk.getPos().equals(screen.stageOwner())) continue;
                boolean occupied = rooms.values().stream().anyMatch(r -> r != this && r.patch != null
                        && r.desk.getWorld() == desk.getWorld() && r.patch.screens().contains(pos));
                if (!occupied) screens.add(pos);
            }
            var next = new Screening.Patch(desk.getPos(), desk.getMasterVolume(), screens,
                    new LinkedHashSet<>(desk.speakerLandmarks().stream().limit(Screening.LIMIT).toList()));
            boolean changed = !next.equals(patch);
            patch = next;
            String data = changed ? patch.encode() : "";
            for (var seat : List.copyOf(seats.values())) {
                if (seat.room != this) continue;
                if (seconds - seat.heartbeat > 12 || !nearby(seat.viewer)) seat.close("已离开放映范围");
                else if (changed) send(seat.viewer,FILM_PATCH,seat.key,data);
            }
            var hostName = host.getName().getString();
            if (!hostName.matches("[a-zA-Z0-9_]{1,16}")) hostName="Stage";
            var info = new Screening.Notice(desk.getPos(),hostName,quality,audience(),cap,sound).encode();
            invited.removeIf(player -> {
                if (nearby(player)) return false;
                send(player,FILM_END,id,"");
                return true;
            });
            for (var player : host.getServerWorld().getPlayers()) {
                if (nearby(player) && (invited.add(player) || !notice.equals(info)))
                    send(player,FILM_INVITE,id,info);
            }
            notice = info;
        }
        void stop(String reason) {
            if (!rooms.remove(id,this)) return;
            if (upstream!=null) upstream.close();
            for (var seat : List.copyOf(seats.values())) if (seat.room == this) seat.close(reason);
            for (var player : invited) if (player != host) send(player,FILM_END,id,reason);
            send(host,FILM_END,id,reason);
            invited.clear();
        }
    }

    private static void send(ServerPlayerEntity p, StageSignal.Kind kind, UUID id, String message) {
        if (ServerPlayNetworking.canSend(p,StageSignal.ID))
            ServerPlayNetworking.send(p,new StageSignal(kind,id,message));
    }

    private static void open(ServerPlayerEntity p, StageSignal msg) {
        if (!ConsoleAccessControl.allow(p,"film-host",700) || p.isSpectator() ||
                !(p.currentScreenHandler instanceof MusicConsoleScreenHandler h)
                || !(LoadedWorldAccess.getBlockEntity(p.getServerWorld(),h.getConsolePos()) instanceof MusicConsoleBlockEntity desk)
                || !ConsoleAccessControl.canControlConsole(p,desk)) {
            send(p,FILM_DENY,msg.session(),"请在有操作权限的控制台开播放映");
            return;
        }
        if (rooms.size() >= 16 || rooms.values().stream().anyMatch(r -> r.host == p || r.desk == desk)) {
            send(p,FILM_DENY,msg.session(),"已有放映占用，或服务器场次已满");
            return;
        }
        if (!msg.body().matches("[1-9][0-9]{0,2}")) return;
        int capacity = Integer.parseInt(msg.body());
        var services = StageServices.get();
        if (capacity>Screening.CAPACITY && (services==null || services.relay==null || capacity>services.relay.capacity)) {
            send(p,FILM_DENY,msg.session(),"服主未启用此转播人数");
            return;
        }
        var room = new Room(p,desk,capacity);
        rooms.put(room.id,room);
        send(p,FILM_GRANTED,msg.session(),room.id+"|"+desk.getPos().asLong());
    }

    static void receive(ServerPlayerEntity p, StageSignal msg) {
        UUID id = msg.session();
        var kind = msg.kind();
        String text = msg.body();
        if (kind == FILM_OPEN) { open(p,msg); return; }
        var room = rooms.get(id);
        if (room != null) {
            if (kind == FILM_JOIN) {
                int requested = Screening.quality(text);
                if (requested < 0 || requested == 0 && !room.sound ||
                        room.relay!=null && requested>0 && requested!=room.quality || !room.valid() || room.quality == 0 || room.patch == null ||
                        !room.invited.contains(p) || !room.nearby(p) || !ConsoleAccessControl.allow(p,"film-seat",350)) {
                    send(p,FILM_DENY,id,"请在放映现场重新加入");
                    return;
                }
                for (var old : List.copyOf(seats.values())) if (old.viewer == p) old.close("");
                if (p != room.host && room.audience() >= room.cap) {
                    send(p,FILM_DENY,id,"本场观看人数已满");
                    return;
                }
                int quality = Math.min(requested,room.quality);
                var seat = new Seat(room,p,quality);
                seats.put(seat.key,seat);
                send(p,FILM_VIEW,seat.key,room.id+"|"+quality+(room.following ? "t" : "")+"|"+room.patch.encode());
                if (room.following) send(p,SHOW_FILM,seat.key,room.action);
                if (room.relay==null) send(room.host,FILM_PEER,seat.key,room.id+"|"+quality);
                return;
            }
            if (room.host != p) return;
            if (kind == FILM_END) room.stop("放映结束");
            if (kind == FILM_PULSE) room.heartbeat = seconds;
            if (kind == FILM_RELAY && room.valid()) room.publish(text);
            if (kind == FILM_LIVE && room.quality == 0 && (room.relay==null || room.published)
                    && text.matches("[1-4]t?s?")) {
                room.following = text.contains("t");
                room.sound = !text.endsWith("s");
                room.quality = text.charAt(0)-'0';
                room.tick();
            }
            return;
        }
        var seat = seats.get(id);
        if (seat == null || !seat.room.valid() || !seat.room.nearby(seat.viewer)) return;
        if (kind == FILM_DROP && (seat.viewer == p || seat.room.host == p)) {
            seat.close(p == seat.room.host && "network".equals(text) ? "network" : "已离开放映");
        } else if (kind == FILM_PULSE && seat.viewer == p) {
            seat.heartbeat = seconds;
        } else if (kind == FILM_VIDEO && seat.viewer == p && ("0".equals(text) || "1".equals(text))) {
            seat.video(text.equals("1"));
        } else if (seat.room.relay!=null) {
            if (kind==FILM_RELAY && seat.viewer==p) seat.subscribe(text);
        } else if (kind == FILM_RESTART && p==seat.viewer && seat.answered && seconds>=seat.nextRestart
                && ConsoleAccessControl.allow(p,"film-restart",5000)) {
            send(seat.room.host,FILM_RESTART,id,"");
        } else if (kind == FILM_OFFER && p == seat.room.host &&
                (!seat.offered || seat.answered && seconds>=seat.nextRestart)) {
            // Only the host offers. A restart reuses its original, authorized seat and media tracks.
            if (seat.offered) seat.nextRestart=seconds+6;
            seat.offered = true;
            seat.answered = false;
            send(seat.viewer,FILM_OFFER,id,text);
        } else if (kind == FILM_ANSWER && p == seat.viewer && seat.offered && !seat.answered) {
            seat.answered = true;
            send(seat.room.host,FILM_ANSWER,id,text);
        }
    }

    static boolean following(MusicConsoleBlockEntity desk) {
        return rooms.values().stream().anyMatch(r -> r.desk==desk && r.following && r.valid());
    }

    static void sync(MusicConsoleBlockEntity desk,com.example.block.ShowTimeline.Video state,long now,boolean force) {
        for (var room:rooms.values()) {
            if (room.desk!=desk || !room.following) continue;
            boolean changed=!state.action().equals(room.action);
            if (!changed && !force) return;
            room.action=state.action();
            send(room.host,SHOW_FILM,room.id,room.action+"|"+state.position()+"|"+now);
            if (changed) for (var seat:seats.values())
                if (seat.room==room) send(seat.viewer,SHOW_FILM,seat.key,room.action);
            return;
        }
    }

    static void tick() {
        seconds++;
        for (var room : List.copyOf(rooms.values())) room.tick();
    }

    static void disconnect(Object player) {
        for (var seat : List.copyOf(seats.values())) if (seat.viewer == player) seat.close("");
        for (var room : List.copyOf(rooms.values())) {
            room.invited.remove(player);
            if (room.host == player) room.stop("房主离开");
        }
    }

    public static void standby(MusicConsoleBlockEntity console) {
        for (var room : List.copyOf(rooms.values()))
            if (room.desk == console) room.stop("全场待机");
    }

    /** A confirmed change of relay credentials revokes the previous leases,
     * including WHIP/WHEP offers still waiting on the I/O executor. */
    static void relayChanged() {
        for (var room : List.copyOf(rooms.values()))
            if (room.relay!=null) room.stop("转播配置已变更，请重新开播");
    }

    static void clear() {
        for (var r : rooms.values()) if (r.upstream!=null) r.upstream.close();
        for (var s : seats.values()) {
            if (s.voice!=null) s.voice.close();
            if (s.picture!=null) s.picture.close();
        }
        seats.clear();
        rooms.clear();
        seconds=0;
    }
}
