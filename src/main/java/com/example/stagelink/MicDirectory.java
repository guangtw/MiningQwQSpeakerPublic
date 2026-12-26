package com.example.stagelink;

import com.example.audio.soundfield.MicDucking;
import com.example.block.*;
import com.example.network.ConsoleAccessControl;
import com.example.network.SpeakerPlayPacket;
import com.example.screen.MusicConsoleScreenHandler;
import com.example.util.LoadedWorldAccess;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.*;

import static com.example.stagelink.StageSignal.Kind.*;

/** Server-thread patch bay. A grant is scoped to a player, a loaded console and one input. */
public final class MicDirectory {
    private static final UUID ZERO=new UUID(0,0);
    private static final Map<ServerPlayerEntity,MusicConsoleBlockEntity> listeners=new LinkedHashMap<>();
    private static final Map<ServerPlayerEntity,Input> inputs=new LinkedHashMap<>();
    private static final Map<UUID,Link> links=new HashMap<>();
    private static final Set<ServerPlayerEntity> watching=new HashSet<>();
    private static final Map<MusicConsoleBlockEntity,MicSpotlight> spots=new IdentityHashMap<>();
    private static final Set<MusicConsoleBlockEntity> changed=Collections.newSetFromMap(new IdentityHashMap<>());
    private static int tick;

    private static final class Input {
        final ServerPlayerEntity player;
        final MusicConsoleBlockEntity console;
        final int channel;
        final BlockPos stand;
        final UUID token;
        int level, heartbeat=tick;

        Input(ServerPlayerEntity player,MusicConsoleBlockEntity console,int channel,BlockPos stand,UUID token) {
            this.player=player;
            this.console=console;
            this.channel=channel;
            this.stand=stand;
            this.token=token;
        }

        boolean valid() {
            if (!present(player,console) || player.isSpectator() || !player.isAlive()
                    || player.getBlockPos().getSquaredDistance(console.getPos())>32*32
                    || !rack(console,ModBlocks.MIC_RECEIVER)) return false;
            return stand==null ? handheld(player) : player.squaredDistanceTo(stand.getX()+.5,stand.getY()+.5,stand.getZ()+.5)<=6.25
                    && player.getServerWorld().isChunkLoaded(stand)
                    && player.getServerWorld().getBlockState(stand).isOf(ModBlocks.MIC_STAND);
        }
    }

    private static final class Link {
        final Input in;
        final ServerPlayerEntity ear;
        final UUID id=UUID.randomUUID();
        boolean offered,answered,game;
        int nextFrame;
        void connect(boolean viaGame) {
            game=viaGame;
            route="";
            String prefix=viaGame?"!":"";
            send(ear,MIC_RX,id,prefix+in.console.getPos().asLong());
            send(in.player,MIC_TX,id,prefix+in.token);
        }
        String route="";
        Link(Input in,ServerPlayerEntity ear) {this.in=in;this.ear=ear;}
        void close() {
            send(ear,MIC_DROP,id,"");
            send(in.player,MIC_DROP,id,"");
        }
    }

    private static void send(ServerPlayerEntity p,StageSignal.Kind kind,UUID id,String body) {
        if(ServerPlayNetworking.canSend(p,StageSignal.ID)) ServerPlayNetworking.send(p,new StageSignal(kind,id,body));
    }

    private static boolean present(ServerPlayerEntity p,MusicConsoleBlockEntity c) {
        return !c.isRemoved() && c.getWorld()==p.getServerWorld() &&
                LoadedWorldAccess.getBlockEntity(p.getServerWorld(),c.getPos())==c;
    }

    static boolean mixer(MusicConsoleBlockEntity console) { return rack(console, ModBlocks.MIC_MIXER); }

    private static boolean rack(MusicConsoleBlockEntity c,net.minecraft.block.Block block) {
        var w=c.getWorld();
        for(var side:Direction.values()) {
            var pos=c.getPos().offset(side);
            if(w.isChunkLoaded(pos) && w.getBlockState(pos).isOf(block)) return true;
        }
        return false;
    }

    /** Mirror the physical six-way rack connection. A stand can target only a loaded, usable stage. */
    public static MusicConsoleBlockEntity controlFor(ServerPlayerEntity p, com.example.block.MicUnitEntity unit) {
        var world=unit.getWorld();
        var pos=unit.getPos();
        if (world==null || unit.isRemoved() || p.squaredDistanceTo(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5)>64)
            return null;
        if (unit.getCachedState().isOf(ModBlocks.MIC_STAND)) {
            return com.example.audio.ConcertAudioManager.getLoadedConsoles(world).stream()
                    .filter(c -> !c.isRemoved() && c.getPos().getSquaredDistance(pos)<=32*32
                            && ConsoleAccessControl.canControlConsole(p,c) && rack(c,ModBlocks.MIC_RECEIVER))
                    .min(java.util.Comparator.<MusicConsoleBlockEntity>comparingDouble(c -> c.getPos().getSquaredDistance(pos))
                            .thenComparingLong(c -> c.getPos().asLong())).orElse(null);
        }
        for (var side:Direction.values())
            if (LoadedWorldAccess.getBlockEntity(world,pos.offset(side)) instanceof MusicConsoleBlockEntity c &&
                    ConsoleAccessControl.canControlConsole(p,c)) return c;
        return null;
    }

    private static boolean handheld(ServerPlayerEntity p) {
        return p.getMainHandStack().isOf(ModItems.MICROPHONE) || p.getOffHandStack().isOf(ModItems.MICROPHONE);
    }

    private static BlockPos stand(ServerPlayerEntity p) {
        if(handheld(p)) return null;
        var w=p.getServerWorld();
        BlockPos best=null;
        double distance=6.25;
        for(var pos:BlockPos.iterate(p.getBlockPos().add(-3,-3,-3),p.getBlockPos().add(3,3,3))) {
            if(!w.isChunkLoaded(pos) || !w.getBlockState(pos).isOf(ModBlocks.MIC_STAND)) continue;
            double d=p.squaredDistanceTo(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5);
            if(d<=distance) { best=pos.toImmutable(); distance=d; }
        }
        return best;
    }

    private static MusicConsoleBlockEntity desk(ServerPlayerEntity p) {
        if(!(p.currentScreenHandler instanceof MusicConsoleScreenHandler h)) return null;
        return LoadedWorldAccess.getBlockEntity(p.getServerWorld(),h.getConsolePos()) instanceof MusicConsoleBlockEntity c &&
                ConsoleAccessControl.canControlConsole(p,c) ? c : null;
    }

    static void routeChanged(ServerPlayerEntity p,int selection) {
        links.values().removeIf(l->{
            if (l.in.player!=p && l.ear!=p || selection==1 || l.game==(selection==2)) return false;
            l.close();
            return true;
        });
    }

    static void fragment(ServerPlayerEntity sender,StageParcel data,boolean rateLimited) {
        var l=links.get(data.session());
        if (l==null || l.in.player!=sender || !l.game) return;
        // The game channel is reliable and ordered. Reject gaps instead of silently wedging the decoder.
        if (rateLimited || l.nextFrame!=data.index() || !StageDirectory.canRelay(sender,l.ear,true) || listeners.get(l.ear)!=l.in.console || !l.in.valid()) {
            links.remove(l.id);
            l.close();
            return;
        }
        if (!StageServices.get().voice.frame(data.data().length,System.nanoTime())) {
            links.remove(l.id);
            l.close();
            send(l.ear,ROUTE_NOTICE,l.id,"本小时人声中转额度已用完");
            send(sender,ROUTE_NOTICE,l.id,"本小时人声中转额度已用完");
            return;
        }
        l.nextFrame++;
        ServerPlayNetworking.send(l.ear,data);
    }

    static void receive(ServerPlayerEntity p,StageSignal m) {
        UUID id=m.session();
        String text=m.body();
        switch(m.kind()) {
            case MIC_BACKUP -> {
                var link=links.get(id);
                if (link==null || link.game || link.ear!=p && link.in.player!=p) return;
                if (StageDirectory.canRelay(link.ear,link.in.player,true) && link.in.valid() &&
                        StageServices.get().voice.available(System.nanoTime())>=2L*(96+RelayBudget.OPUS)) link.connect(true);
                else { links.remove(id); link.close(); }
            }
            case MIC_DROP, MIC_SDP -> {
                var link=links.get(id);
                if(link==null || link.ear!=p && link.in.player!=p) return;
                if(m.kind()==MIC_DROP) { links.remove(id); link.close(); return; }
                if(link.game || !link.in.valid() || !text.startsWith("{")) return;
                if(link.in.player==p && !link.offered) {
                    link.offered=true;
                    send(link.ear,MIC_SDP,id,text);
                } else if(link.ear==p && link.offered && !link.answered) {
                    link.answered=true;
                    send(link.in.player,MIC_SDP,id,text);
                }
            }
            case MIC_OFF -> disarm(p,"已关闭话筒");
            case MIC_LEVEL -> {
                var in=inputs.get(p);
                if(in!=null && in.token.equals(id) && text.matches("[0-9]{1,3}")) {
                    in.level=Math.min(100,Integer.parseInt(text));
                    in.heartbeat=tick;
                }
            }
            case MIC_LISTEN -> {
                if(text.isEmpty()) { listeners.remove(p); drop(p,false); return; }
                if(!ConsoleAccessControl.allow(p,"mic-listen",250)) return;
                var c=desk(p);
                if(text.equals("near")) {
                    c=inputs.values().stream().map(i->i.console).distinct().filter(d->present(p,d))
                            .filter(d->d.speakerLandmarks().stream().anyMatch(b->SpeakerPlayPacket.isWithinDeliveryRadius(p,b)))
                            .min(Comparator.comparingDouble(d->p.getBlockPos().getSquaredDistance(d.getPos()))).orElse(null);
                } else if(c!=null && !text.equals(""+c.getPos().asLong())) c=null;
                drop(p,false);
                if(c==null) listeners.remove(p); else listeners.put(p,c);
                send(p,MIC_LISTEN,id,c==null ? "" : ""+c.getPos().asLong());
            }
            case MIC_PANEL -> {
                if(desk(p)!=null) watching.add(p);
            }
            case MIC_FADER -> {
                var c=desk(p);
                if(c==null || !mixer(c)) return;
                if(text.matches("duck:[0-2]")) c.micDucking(MicDucking.fromId(text.charAt(5)-'0'));
                else if(text.matches("[0-3]:[0-9]{1,3}")) c.micGain(text.charAt(0)-'0',Integer.parseInt(text.substring(2)));
            }
            case MIC_ARM -> {
                var c=desk(p);
                if(c==null || !text.matches("[0-3]") || !ConsoleAccessControl.allow(p,"mic-arm",300)) {
                    send(p,MIC_ACK,id,"请在控制台重新连接"); return;
                }
                var in=new Input(p,c,Integer.parseInt(text),stand(p),id);
                if(!in.valid()) { send(p,MIC_ACK,id,"需要接收机和手持麦或附近的立麦");return; }
                for(var other:inputs.values()) if(other.player!=p && other.console.getWorld()==c.getWorld()
                        && (other.console==c && other.channel==in.channel || in.stand!=null && in.stand.equals(other.stand))) {
                    send(p,MIC_ACK,id,"通道或立麦已被占用");return;
                }
                disarm(p,"");
                inputs.put(p,in);
                send(p,MIC_ACK,id,"ok");
            }
            default -> {}
        }
    }

    private static void drop(Object p,boolean source) {
        links.values().removeIf(l->{
            if((source ? l.in.player : l.ear)!=p) return false;
            l.close();
            return true;
        });
    }

    private static void disarm(Object p,String reason) {
        var in=inputs.remove(p);
        if(in!=null) {
            drop(p,true);
            if(!reason.isEmpty()) send(in.player,MIC_ACK,in.token,reason);
        }
    }

    public static void standby(MusicConsoleBlockEntity c) {
        for(var i:List.copyOf(inputs.values())) if(i.console==c) disarm(i.player,"全场待机");
    }

    static void disconnect(Object player) {
        disarm(player,"");
        listeners.remove(player);
        watching.remove(player);
        drop(player,false);
    }

    static void clear() {
        listeners.clear(); inputs.clear(); links.clear(); watching.clear(); spots.clear(); changed.clear();
    }

    // Send only an entity already visible to the audience and a post-fader meter.
    // Speech, microphone grants and channel labels are never part of this signal.
    private static void lights(MusicConsoleBlockEntity c,MicSpotlight spot) {
        int peak=0,current=0;
        ServerPlayerEntity loudest=null;
        for (var in:inputs.values()) if (in.console==c) {
            int level=in.level*c.micGain(in.channel)/100;
            if (in.player.getId()==spot.performer()) current=level;
            if (level>peak) { peak=level;loudest=in.player; }
        }
        int id=spot.choose(loudest==null ? -1 : loudest.getId(),peak,current);
        if (id<0) return;
        ServerPlayerEntity chosen=null;
        for (var in:inputs.values()) if (in.console==c && in.player.getId()==id && c.micGain(in.channel)>0)
            chosen=in.player;
        if (chosen==null) return;
        var key=new UUID(id,c.getPos().asLong());
        String level=Integer.toString(peak);
        if (c.getWorld() instanceof net.minecraft.server.world.ServerWorld world)
            for (var p:world.getPlayers())
                if (p.getBlockPos().getSquaredDistance(c.getPos())<=128*128 && !chosen.isInvisibleTo(p))
                    send(p,MIC_SPOT,key,level);
    }

    /** Coalesce a drag to one small update per patch-bay tick; no NBT or player data on this path. */
    public static void moved(MusicConsoleBlockEntity c) { changed.add(c); }

    private static void meters(MusicConsoleBlockEntity c,boolean edited) {
        if (c.isRemoved() || !(c.getWorld() instanceof net.minecraft.server.world.ServerWorld world) ||
                LoadedWorldAccess.getBlockEntity(world,c.getPos())!=c) return;
        int levels=0;
        for (var in:inputs.values()) if (in.console==c)
            levels|=(in.level+1)<<(7*in.channel);
        long position=c.getPos().asLong();
        var state=new UUID(MicMeter.pack(c.micLevels(),levels),position);
        var idle=new UUID(MicMeter.pack(c.micLevels(),0),position);
        for (var p:net.fabricmc.fabric.api.networking.v1.PlayerLookup.tracking(c)) {
            if (p.getBlockPos().getSquaredDistance(c.getPos())<=24*24)
                send(p,MIC_RACK,state,"");
            else if (edited) send(p,MIC_RACK,idle,"");
        }
    }

    static void tick() {
        tick++;
        for(var in:List.copyOf(inputs.values())) {
            if(!in.valid() || tick-in.heartbeat>16) disarm(in.player,"话筒离线，请重新连接");
        }
        var activeStages=new HashSet<MusicConsoleBlockEntity>();
        for (var in:inputs.values()) if (activeStages.add(in.console))
            lights(in.console,spots.computeIfAbsent(in.console,k->new MicSpotlight()));
        spots.keySet().retainAll(activeStages);
        for (var c:activeStages) meters(c,changed.remove(c));
        for (var c:changed) meters(c,true);
        changed.clear();
        listeners.entrySet().removeIf(e->!present(e.getKey(),e.getValue()));
        watching.removeIf(p->{
            var c=desk(p);
            if(c==null) return true;
            var panel=new StringBuilder().append(c.getPos().asLong()).append(';')
                    .append(rack(c,ModBlocks.MIC_RECEIVER)?1:0).append(mixer(c)?1:0).append(c.micDucking().id);
            for(int n=0;n<4;n++) {
                panel.append(';').append(c.micGain(n)).append(',');
                for(var in:inputs.values()) if(in.console==c && in.channel==n) {
                    panel.append(in.level).append(',').append(in.player.getName().getString().replaceAll("[,;]",""));
                }
            }
            send(p,MIC_PANEL,ZERO,panel.toString());
            return false;
        });
        var positions=new HashMap<MusicConsoleBlockEntity,List<BlockPos>>();
        var active=new HashSet<UUID>();
        for(var in:inputs.values()) {
            var c=in.console;
            var boxes=positions.computeIfAbsent(c,k->k.speakerLandmarks());
            int count=0;
            for(var e:listeners.entrySet()) {
                var ear=e.getKey();
                if(ear==in.player || e.getValue()!=c || count>=8) continue;
                var feed=boxes.stream().filter(b->SpeakerPlayPacket.isWithinDeliveryRadius(ear,b)).toList();
                if(feed.isEmpty()) continue;
                count++;
                var link=links.values().stream().filter(l->l.in==in && l.ear==ear).findFirst().orElse(null);
                if(link==null) {
                    if(links.size()>=128 || tick%4!=0) continue;
                    boolean viaGame=StageDirectory.requiresRelay(ear,in.player,true);
                    if (viaGame && (!StageDirectory.canRelay(ear,in.player,true) ||
                            StageServices.get().voice.available(System.nanoTime())<2L*(96+RelayBudget.OPUS))) continue;
                    link=new Link(in,ear);
                    links.put(link.id,link);
                    link.connect(viaGame);
                }
                active.add(link.id);
                var route=new StringBuilder().append(c.micGain(in.channel)).append(',').append(c.getMasterVolume());
                for(var b:feed) route.append(',').append(b.asLong());
                String msg=route.append(';').append(c.micDucking().id).toString();
                if(!link.route.equals(msg)) {
                    link.route=msg;
                    send(ear,MIC_ROUTE,link.id,msg);
                }
            }
        }
        links.values().removeIf(l->{if(active.contains(l.id)) return false; l.close(); return true;});
    }
}
