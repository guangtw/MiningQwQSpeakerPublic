package com.example.stagelink;

import com.example.audio.soundfield.MicDucking;
import com.example.audio.ClientConcertAudioManager;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static com.example.stagelink.StageSignal.Kind.*;

/** No network packet can enable recording or choose a capture device. */
public final class MicClient {
    private final Consumer<StageSignal> network;
    private final Map<UUID,StagePeer> links=new HashMap<>();
    private final List<MicPipe> outputs=new CopyOnWriteArrayList<>();
    private final MicInput input=new MicInput();
    private static final UUID ZERO=new UUID(0,0);
    private UUID token,subscription;
    private boolean prompt;
    private BlockPos listening,desk;
    private Object world;
    private boolean granted,latched;
    private volatile long frameAt;

    /** Only locally captured frames can light the transmitter. An armed but idle channel stays dark. */
    public static boolean transmitting() {
        var mic=StageClient.microphone();
        if (mic==null || !mic.granted) return false;
        long last=mic.frameAt;
        return last!=0 && System.nanoTime()-last < 160_000_000L;
    }

    private void transmit(byte[] frame) {
        for (var pipe:outputs) pipe.push(frame);
        frameAt=System.nanoTime();
    }

    private final Map<Long,Spot> spots=new HashMap<>();
    private final Map<Long,MicMeter.Motion> meters=new HashMap<>();

    public static MicMeter meters(com.example.block.MusicConsoleBlockEntity c) {
        var mic=StageClient.microphone();
        var motion=mic==null ? null : mic.meters.get(c.getPos().asLong());
        if (motion!=null && motion.target().gains()==c.micLevels() && motion.target().master()==c.getMasterVolume())
            return motion.at(System.nanoTime());
        return new MicMeter(c.micLevels(),0,c.getMasterVolume());
    }

    private record Spot(int id, float from, float peak, long stamp) {
        float amount(long now) {
            float age=Math.max(0,(now-stamp)/1e6f);
            float blend=Math.min(1,age/(peak>from ? 70 : 235));
            float amplitude=from+(peak-from)*blend;
            return amplitude*Math.clamp((650-age)/360,0f,1f);
        }
    }

    public static int performer(long desk) {
        var mic=StageClient.microphone();
        var spot=mic==null ? null : mic.spots.get(desk);
        return spot!=null && System.nanoTime()-spot.stamp()<850_000_000L ? spot.id() : -1;
    }

    public static float vocal(long desk) {
        var mic=StageClient.microphone();
        var spot=mic==null ? null : mic.spots.get(desk);
        return spot==null ? 0 : spot.amount(System.nanoTime());
    }
    private int pending,channel,ticks;
    private String status="手持麦或靠近立麦，选通道后按住 V 说话";
    public BlockPos panel;
    public boolean receiver,mixer;
    public MicDucking ducking=MicDucking.SPEECH;
    public void nextDucking() { if(mixer) send(MIC_FADER,ZERO,"duck:"+ducking.next().id); }
    public final int[] gains={100,100,100,100},levels=new int[4];
    public final String[] names={"","","",""};

    MicClient(Consumer<StageSignal> network) { this.network=network; }
    private void send(StageSignal.Kind k,UUID id,String body) {
        network.accept(new StageSignal(k,id,body));
    }

    public void monitor(BlockPos pos) {
        if(!pos.equals(panel)) {
            receiver=mixer=false;
            Arrays.fill(names,"");
            Arrays.fill(levels,0);
            panel=pos;
        }
        send(MIC_PANEL,ZERO,"");
    }

    public String device() { return input.deviceName(); }
    public int cleanup() { return input.cleanup; }
    public void nextCleanup() { if (!live()) input.cleanup=(input.cleanup+1)%3; }
    public int trim() {return input.gain;}
    public int threshold() {return input.gate;}
    public void nextDevice() { input.next(); }
    public void nextGain() { input.gain=input.gain>=200 ? 50 : input.gain+25; }
    public void nextGate() { input.gate=switch(input.gate){case 45->35;case 35->0;case 0->55;default->45;}; }
    public void fader(int i,int gain) { send(MIC_FADER,ZERO,i+":"+Math.clamp(gain,0,100)); }
    public boolean armed() {return token!=null;}
    public boolean live() {return input.live;}
    public boolean free() {return latched;}
    public boolean listening() {return listening!=null;}
    public String status() {
        boolean relay=links.values().stream().anyMatch(l->l.game);
        if(!granted) return status+(relay?" · 游戏中转":"");
        return "CH "+(channel+1)+(live() ? "  ● 发送中  "+input.level+"%" : "  待命  ·  按住 V")
                +"  /  "+links.values().stream().filter(l->l.sending && "connected".equals(l.phase)).count()+(relay?" 路 · 游戏中转":" 路");
    }

    void requestListening() { prompt=true; }

    public void listen(BlockPos pos) {
        subscribe(pos==null ? "" : ""+pos.asLong());
    }

    private void subscribe(String request) {
        closeSide(false);
        listening=null;
        subscription=request.isEmpty()?null:UUID.randomUUID();
        send(MIC_LISTEN,subscription==null ? ZERO : subscription,request);
    }

    public void arm(BlockPos pos,int index) {
        if(token!=null) off();
        token=UUID.randomUUID();
        desk=pos;
        channel=index;
        pending=ticks;
        status="正在检查接收机与话筒…";
        send(MIC_ARM,token,""+index);
    }

    public void latch() { if(granted) latched=!latched; }

    private void closeSide(boolean sender) {
        links.values().removeIf(link->{
            if(link.sending!=sender) return false;
            outputs.remove(link.voice);
            link.close();
            return true;
        });
        if(!sender) patch();
    }

    public void off() {
        if(token!=null) send(MIC_OFF,token,"");
        stop("已断开话筒");
    }

    private void stop(String reason) {
        token=null;
        desk=null;
        granted=latched=false;
        input.stop();
        frameAt=0;
        closeSide(true);
        status=reason;
    }

    void clear() {
        stop("话筒已断开");
        closeSide(false);
        prompt=false;
        subscription=null;
        spots.clear();
        meters.clear();
        listening=panel=null;
        world=null;
    }

    private boolean routed;

    private void patch() {
        var screening=StageClient.screening();
        if (!routed && links.isEmpty() && (screening == null || !screening.watching())) return;
        Map<BlockPos,BlockPos> boxes=new HashMap<>();
        for(var link:links.values()) if(!link.sending && "connected".equals(link.phase)) link.voice.refresh(boxes);
        if(screening!=null) screening.refresh(boxes);
        routed=!boxes.isEmpty();
        ClientConcertAudioManager.getInstance().patchMicrophones(boxes);
    }

    void tick(MinecraftClient c) {
        ticks++;
        if(world!=null && world!=c.world) {off();listen(null);spots.clear();meters.clear();}
        if(ticks%40==0) meters.values().removeIf(m -> System.nanoTime()-m.stamp()>1_000_000_000L);
        if(ticks%80==0) spots.values().removeIf(s -> System.nanoTime()-s.stamp()>1_000_000_000L);
        world=c.world;
        if(prompt && c.currentScreen==null) {
            prompt=false;
            c.setScreen(new net.minecraft.client.gui.screen.ConfirmScreen(yes->{
                if(yes && StageClient.microphone()==this) subscribe("near");
                c.setScreen(null);
            }, Text.literal("收听最近的舞台话筒？"),
                    Text.literal("仅接收人声，不会开麦。直连会向发言人暴露 IP。可用 /stagelink mute 离开。")));
        }
        if(armed() && !granted && ticks-pending>100) { off();status="连接超时"; }
        if(granted) {
            boolean focused=c.isWindowFocused() && c.getOverlay()==null && c.player.isAlive();
            boolean key=focused && c.currentScreen==null && InputUtil.isKeyPressed(c.getWindow().getHandle(),86);
            if(!focused || c.currentScreen!=null && !(c.currentScreen instanceof com.example.screen.MusicConsoleScreen)) latched=false;
            boolean active=focused && (key || latched && (c.currentScreen==null || c.currentScreen instanceof com.example.screen.MusicConsoleScreen));
            if(input.failure!=null) {
                String message=input.failure;
                input.failure=null;
                off();
                status=message;
                c.player.sendMessage(Text.literal(message),true);
            } else {
                input.renew();
                if(active && !live()) input.start(this::transmit);
                if(!active && live()) { input.stop(); frameAt=0; }
                if(ticks%5==0) {
                    send(MIC_LEVEL,token,""+input.meter());
                    if(live()) c.player.sendMessage(Text.literal("§a● MIC "+(channel+1)+"  "+input.level+"%  ·  "+outputs.size()+" 路"),true);
                }
            }
        }
        for (var entry:links.entrySet()) {
            var link=entry.getValue();
            if (!link.game || !link.sending || !granted || !StageClient.network().canCarry(true)) continue;
            for (int i=0;i<5;i++) {
                var frame=link.encoded();
                if (frame==null) break;
                StageClient.forward(new StageParcel(entry.getKey(),true,link.nextFrame++,frame));
            }
        }
        if(ticks%5!=0) return;
        for(var id:List.copyOf(links.keySet())) {
            var link=links.get(id);
            long now=System.nanoTime();
            boolean backup=!link.game && StageClient.network().canCarry(true);
            boolean timeout=!"connected".equals(link.phase) && now-link.started>(backup?10L:22L)*1_000_000_000L;
            if (link.error!=null || timeout || link.game && !StageClient.network().canCarry(true)) {
                if (backup && link.backupAt==0) {
                    link.backupAt=now;
                    send(MIC_BACKUP,id,"");
                    continue;
                }
                if (backup && now-link.backupAt<4_000_000_000L) continue;
                drop(id);
                send(MIC_DROP,id,"");
                status=link.game?"人声中转已断开":"语音直连失败，请检查网络或中继设置";
            }
        }
        patch();
    }

    void fragment(StageParcel data) {
        var link=links.get(data.session());
        if (link==null || !link.game || link.sending || listening==null || data.index()!=link.nextFrame) return;
        link.nextFrame++;
        link.enqueue(data.data());
    }

    private void drop(UUID id) {
        var link=links.remove(id);
        if(link!=null) {
            outputs.remove(link.voice);
            link.close();
            if(!link.sending) patch();
        }
    }

    void receive(StageSignal msg) {
        var id=msg.session();
        var body=msg.body();
        try {
            switch(msg.kind()) {
                case MIC_RACK -> {
                    long position=id.getLeastSignificantBits();
                    if (meters.size()>=256 && !meters.containsKey(position)) return;
                    var w=MinecraftClient.getInstance().world;
                    if (!(com.example.util.LoadedWorldAccess.getBlockEntity(w,BlockPos.fromLong(position))
                            instanceof com.example.block.MusicConsoleBlockEntity c)) return;
                    var state=MicMeter.unpack(id.getMostSignificantBits(),c.getMasterVolume());
                    var before=meters(c);
                    c.previewMicLevels(state.gains());
                    meters.put(position,new MicMeter.Motion(before,state,System.nanoTime()));
                }
                case MIC_SPOT -> {
                    long actor=id.getMostSignificantBits(), venue=id.getLeastSignificantBits();
                    if (actor<0 || actor>Integer.MAX_VALUE || body.length()>3 || spots.size()>=128 && !spots.containsKey(venue)) return;
                    int level=Math.clamp(Integer.parseInt(body),0,100);
                    spots.put(venue,new Spot((int)actor,vocal(venue),Math.min(1,(float)Math.sqrt(level*.024)),System.nanoTime()));
                }
                case MIC_LISTEN -> {
                    if(!id.equals(subscription)) return;
                    listening=body.isEmpty()?null:BlockPos.fromLong(Long.parseLong(body));
                    status=listening==null ? "附近没有已接入的话筒" : "已接收本台话筒  ·  建议使用耳机";
                    var player=MinecraftClient.getInstance().player;
                    if(player!=null) player.sendMessage(Text.literal(status),true);
                }
                case MIC_ACK -> {
                    if(!id.equals(token)) return;
                    if(body.equals("ok")) granted=true;
                    else stop(body);
                }
                case MIC_PANEL -> {
                    var fields=body.split(";");
                    if(panel==null || fields.length!=6 || !fields[0].equals(""+panel.asLong()) || !fields[1].matches("[01]{2}[0-2]?")) return;
                    receiver=fields[1].charAt(0)=='1';
                    mixer=fields[1].charAt(1)=='1';
                    ducking=MicDucking.fromId(fields[1].length()==3 ? fields[1].charAt(2)-'0' : 0);
                    for(int i=0;i<4;i++) {
                        var row=fields[2+i].split(",",-1);
                        gains[i]=Math.clamp(Integer.parseInt(row[0]),0,100);
                        levels[i]=row.length==3 ? Math.clamp(Integer.parseInt(row[1]),0,100) : 0;
                        names[i]=row.length==3 ? row[2] : "";
                    }
                }
                case MIC_RX, MIC_TX -> {
                    boolean tx=msg.kind()==MIC_TX;
                    boolean game=body.startsWith("!");
                    String value=game?body.substring(1):body;
                    if (game ? !StageClient.network().canCarry(true) : StageClient.network().requiresGame(true)) {
                        send(MIC_DROP,id,""); return;
                    }
                    if(tx ? !granted || !value.equals(token.toString()) : listening==null || !value.equals(""+listening.asLong())) return;
                    var old=links.get(id);
                    if (old!=null) {
                        if (!game || old.game || old.sending!=tx) return;
                        drop(id);
                    }
                    if (links.size()>=12) return;
                    var pipe=new MicPipe(tx ? desk : listening);
                    var peer=new StagePeer(null,tx,sdp->MinecraftClient.getInstance().execute(()->{
                        // A game-relayed replacement can reuse the direct link's id.
                        var current=links.get(id);
                        if(current!=null && current.voice==pipe && !current.game) send(MIC_SDP,id,sdp);
                    }),pipe,game);
                    links.put(id,peer);
                    if(tx) outputs.add(pipe);
                }
                case MIC_SDP -> { if(links.containsKey(id)) links.get(id).remote(body); }
                case MIC_ROUTE -> { var peer=links.get(id); if(peer!=null && !peer.sending) peer.voice.route(body); }
                case MIC_DROP -> drop(id);
                default -> {}
            }
        } catch(Exception | LinkageError failure) {
            drop(id);
            send(MIC_DROP,id,"");
            status="话筒连接失败，请检查 StageLink";
        }
    }
}
