package com.example.stagelink;

import com.example.block.MusicConsoleBlockEntity;
import com.example.block.ShowTimeline.*;
import com.example.network.ConsoleAccessControl;
import com.example.network.StageRigPacket;
import com.example.screen.MusicConsoleScreenHandler;
import com.example.util.LoadedWorldAccess;
import com.example.util.SaveSafety;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;

import java.util.*;

import static com.example.stagelink.StageSignal.Kind.*;

/** Server-thread conductor. The program lives in the console, the performance lives only in memory. */
public final class ShowDirectory {
    private static final Map<MusicConsoleBlockEntity, Live> running = new IdentityHashMap<>();

    private static final class Live {
        final Program score;
        final boolean music, lights, film, mix;
        final int[] initialGains;
        final Map<BlockPos,StageRigPacket.Lamp> initial = new HashMap<>();
        final Map<Integer,Map<BlockPos,StageRigPacket.Lamp>> looks = new HashMap<>();
        Transport transport = Transport.STOP;
        long nextSync, lap = -1;
        Cue song, light, faders;

        Live(MusicConsoleBlockEntity desk) {
            score=desk.timeline().program();
            music=score.uses(Lane.SONG);
            lights=score.uses(Lane.LIGHT);
            film=score.uses(Lane.FILM);
            mix=score.uses(Lane.MIX);
            if (score.cues().isEmpty()) throw new IllegalArgumentException("请先添加演出动作");
            if (mix && !MicDirectory.mixer(desk)) throw new IllegalArgumentException("请在控制台旁连接调音台");
            if (film && !ScreeningDirectory.following(desk))
                throw new IllegalArgumentException("请先在放映页选择本地视频并勾选跟随演出");
            initialGains=new int[]{desk.micGain(0),desk.micGain(1),desk.micGain(2),desk.micGain(3)};
            if (lights) {
                for (var l : StageRigPacket.capture(desk,null).lamps()) initial.put(l.pos(),l);
            }
            for (var c : score.cues()) {
                if (c.lane()==Lane.LIGHT) {
                    int slot=Integer.parseInt(c.value());
                    if (looks.containsKey(slot)) continue;
                    var look=desk.scenes().recall(slot);
                    if (look==null) throw new IllegalArgumentException("灯光场景 "+(slot+1)+" 已不存在");
                    looks.put(slot,look.fixtures());
                }
                if (c.lane()==Lane.SONG && !c.value().isEmpty() && desk.getSongInfo(c.value())==null)
                    throw new IllegalArgumentException("曲目已移除，请更新音乐轨");
            }
        }

        void locate(MusicConsoleBlockEntity desk,int at,boolean play) {
            long now=System.currentTimeMillis();
            long lead=0;
            var selected=score.latest(Lane.SONG,at);
            if (play && selected!=null && !selected.value().isEmpty())
                lead=at-selected.at() >= 60_000 ? 2400 : 1350;
            transport=new Transport(play ? Mode.PLAYING : Mode.PAUSED,at,now+lead);
            lap=-1;
            nextSync=0;
            update(desk,now);
        }

        void update(MusicConsoleBlockEntity desk,long now) {
            var frame=transport.frame(score,now);
            if (frame.finished()) { stop(desk); return; }
            boolean reset=lap!=frame.lap();
            lap=frame.lap();
            int position=frame.position();
            if (music) {
                var cue=score.latest(Lane.SONG,position);
                if (reset || cue!=song) {
                    song=cue;
                    if (cue==null || cue.value().isEmpty()) {
                        if (desk.isPlaying()) desk.stopPlayback();
                    } else {
                        long target=Math.max(now,transport.anchor());
                        if (!desk.locateShowSong(cue.value(),position-cue.at(),target,transport.mode()==Mode.PLAYING)) {
                            stop(desk);
                            inform(desk,"无法调度曲目，请核对曲库或队列容量");
                            return;
                        }
                    }
                }
            }
            if (lights) {
                var cue=score.latest(Lane.LIGHT,position);
                if (reset || cue!=light) {
                    light=cue;
                    if (cue==null) StageRigPacket.showLights(desk,initial);
                    else StageRigPacket.showLights(desk,looks.get(Integer.parseInt(cue.value())));
                }
            }
            if (mix) {
                var cue=score.latest(Lane.MIX,position);
                if (reset || cue!=faders) {
                    faders=cue;
                    if (MicDirectory.mixer(desk)) setGains(desk, cue==null ? initialGains : cue.gains());
                }
            }
            if (film) {
                var state=score.video(position,transport.mode()==Mode.PLAYING && now>=transport.anchor());
                ScreeningDirectory.sync(desk,state,now,reset || now>=nextSync);
            }
            if (now>=nextSync) {
                nextSync=now+1000;
                pulse(desk,this,now);
            }
        }
    }

    private static void setGains(MusicConsoleBlockEntity desk,int[] levels) {
        for (int i=0;i<4;i++) if (desk.micGain(i)!=levels[i]) desk.micGain(i,levels[i]);
    }

    static void clear() { running.clear(); }
    public static void unload(MusicConsoleBlockEntity desk) { running.remove(desk); }

    public static boolean controlsMusic(MusicConsoleBlockEntity desk) {
        var live=running.get(desk);
        return live!=null && live.music;
    }

    public static void tick(MusicConsoleBlockEntity desk) {
        var live=running.get(desk);
        if (live!=null) live.update(desk,System.currentTimeMillis());
    }

    public static void stop(MusicConsoleBlockEntity desk) {
        var live=running.remove(desk);
        if (live==null) return;
        if (live.music) desk.stopPlayback();
        if (live.mix) setGains(desk,live.initialGains);
        if (live.film) ScreeningDirectory.sync(desk,Video.OUT,System.currentTimeMillis(),true);
        pulse(desk,null,System.currentTimeMillis());
    }

    private static boolean open(ServerPlayerEntity p,MusicConsoleBlockEntity desk) {
        return p.currentScreenHandler instanceof MusicConsoleScreenHandler h && desk.getPos().equals(h.getConsolePos());
    }

    private static void send(ServerPlayerEntity p,MusicConsoleBlockEntity desk,StageSignal.Kind kind,String body) {
        if (ServerPlayNetworking.canSend(p,StageSignal.ID)) ServerPlayNetworking.send(p,new StageSignal(kind,
                new UUID(desk.timeline().revision(),desk.getPos().asLong()),body));
    }

    private static void inform(MusicConsoleBlockEntity desk,String message) {
        if (desk.getWorld() instanceof ServerWorld world)
            for (var p:world.getPlayers()) if (open(p,desk)) send(p,desk,SHOW_ERROR,message);
    }

    private static String clock(MusicConsoleBlockEntity desk,Live live,long now) {
        var c=live==null ? Transport.STOP : live.transport;
        var score=desk.timeline().program();
        return c.mode().name()+"|"+c.base()+"|"+c.anchor()+"|"+score.duration()+"|"+(score.loop()?1:0)+"|"+now;
    }

    private static void pulse(MusicConsoleBlockEntity desk,Live live,long now) {
        if (!(desk.getWorld() instanceof ServerWorld world)) return;
        String data=clock(desk,live,now);
        for (var p : world.getPlayers())
            if (open(p,desk) || desk.getPos().getSquaredDistance(p.getBlockPos())<=192*192)
                send(p,desk,SHOW_CLOCK,data);
    }

    private static void state(ServerPlayerEntity p,MusicConsoleBlockEntity desk) {
        String clock=clock(desk,running.get(desk),System.currentTimeMillis());
        send(p,desk,SHOW_STATE,clock+"|"+desk.timeline().encoded());
    }

    /** Only the open menu can submit edits. A stale revision cannot overwrite another operator. */
    static void receive(ServerPlayerEntity p,StageSignal message) {
        if (message.body().length()>180 || p.isSpectator() || !p.isAlive() ||
                !(p.currentScreenHandler instanceof MusicConsoleScreenHandler menu)) return;
        var position=menu.getConsolePos();
        if (position.asLong()!=message.session().getLeastSignificantBits() ||
                !(LoadedWorldAccess.getBlockEntity(p.getServerWorld(),position) instanceof MusicConsoleBlockEntity desk)
                || !ConsoleAccessControl.canControlConsole(p,desk)) return;
        if (message.body().equals("read")) {
            if (ConsoleAccessControl.allow(p,"show-read",150)) state(p,desk);
            return;
        }
        if (!p.getAbilities().allowModifyWorld || !SaveSafety.isDirtyWriteAllowed(desk.getWorld())) {
            send(p,desk,SHOW_ERROR,"当前无法编辑演出");
            return;
        }
        if (!ConsoleAccessControl.allow(p,"show-edit",50,true)) {
            if (ConsoleAccessControl.allow(p,"show-busy",1000))
                send(p,desk,SHOW_ERROR,"操作过快，请核对演出状态后重试");
            return;
        }
        var timeline=desk.timeline();
        var score=timeline.program();
        var live=running.get(desk);
        String[] f=message.body().split("\\|",-1);
        try {
            if (f.length==1 && f[0].equals("stop")) { stop(desk); return; }
            if (message.session().getMostSignificantBits()!=timeline.revision()) {
                send(p,desk,SHOW_ERROR,"演出已被他人更新，请核对后重试");
                return;
            }
            if (f.length==1 && f[0].equals("pause") && live!=null) {
                int at=live.transport.frame(score,System.currentTimeMillis()).position();
                live.locate(desk,Math.min(score.duration()-1,at),false);
                return;
            }
            if (f.length==2 && (f[0].equals("play") || f[0].equals("seek"))) {
                int at=Integer.parseInt(f[1]);
                if (at<0 || at>=score.duration()) throw new IllegalArgumentException();
                boolean play=f[0].equals("play") || live!=null && live.transport.mode()==Mode.PLAYING;
                if (live==null) {
                    live=new Live(desk);
                    running.put(desk,live);
                }
                live.locate(desk,at,play);
                return;
            }
            if (live!=null) {
                send(p,desk,SHOW_ERROR,"请先结束演出，再修改时间轴");
                return;
            }
            Program next;
            if (f.length==1 && f[0].equals("loop")) next=score.toggleLoop();
            else if (f.length==2 && f[0].equals("length")) next=score.resize(Integer.parseInt(f[1]));
            else if (f.length==2 && f[0].equals("delete")) next=score.remove(Integer.parseInt(f[1]));
            else if (f.length==3 && f[0].equals("move")) next=score.move(Integer.parseInt(f[1]),Integer.parseInt(f[2]));
            else if (f.length==4 && f[0].equals("put")) {
                Lane lane=Lane.valueOf(f[2]);
                String value=f[3];
                if (lane==Lane.MIX) {
                    if (!MicDirectory.mixer(desk)) throw new IllegalArgumentException("请先连接调音台");
                    value=desk.micGain(0)+","+desk.micGain(1)+","+desk.micGain(2)+","+desk.micGain(3);
                }
                var cue=new Cue(Integer.parseInt(f[1]),lane,value);
                if (lane==Lane.SONG && !value.isEmpty() && desk.getSongInfo(value)==null)
                    throw new IllegalArgumentException("请从本世界曲库中选择歌曲");
                if (lane==Lane.LIGHT && desk.scenes().recall(Integer.parseInt(value))==null)
                    throw new IllegalArgumentException("请先在灯光页存入这个场景");
                next=score.put(cue);
            } else return;
            timeline.replace(next);
            desk.markDirty();
            for (var other:p.getServerWorld().getPlayers())
                if (other!=p && open(other,desk) && ConsoleAccessControl.canControlConsole(other,desk)) state(other,desk);
        } catch (IllegalArgumentException | IndexOutOfBoundsException invalid) {
            String reason=invalid.getMessage();
            send(p,desk,SHOW_ERROR,reason!=null && reason.startsWith("请") ? reason :
                    "检查动作是否重叠、越界或超过 96 个");
        } finally {
            state(p,desk);
        }
    }
}
