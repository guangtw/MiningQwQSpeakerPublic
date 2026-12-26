package com.example.stagelink;

import com.example.block.ShowTimeline.*;
import net.minecraft.util.math.BlockPos;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static com.example.stagelink.StageSignal.Kind.*;

/** Only open consoles receive editable lists. A light needs only its stage clock. */
public final class ShowClient {
    public record Score(long revision, Program program) {}
    private record Pulse(Transport transport, int duration, boolean loop, long offset, long seen) {
        Frame frame(long now) {
            var estimate=StageClient.clockOffset();
            return transport.frame(duration,loop, Math.max(0,now-(estimate==null ? offset : estimate)));
        }
    }
    private final Consumer<StageSignal> network;
    private final Map<Long,Pulse> clocks=new HashMap<>();
    private BlockPos editing;
    private Score score;
    private String error="";
    private long errorUntil;
    private Object world;

    ShowClient(Consumer<StageSignal> network) { this.network=network; }

    public void request(BlockPos pos) {
        if (!pos.equals(editing)) {
            editing=pos.toImmutable();
            score=null;
            error="";
        }
        send(pos,"read");
    }

    public void send(BlockPos pos,String command) {
        var data=score(pos);
        if (data==null && !command.equals("read") && !command.equals("stop")) return;
        network.accept(new StageSignal(SHOW_REQUEST,new UUID(data==null ? -1 : data.revision(),pos.asLong()),command));
    }

    /** Index-based edits belong to the exact score the operator saw. A state
     * packet can arrive between a redraw and mouse-up on a different cue. */
    public boolean edit(BlockPos pos,long revision,String command) {
        var data=score(pos);
        if (data==null || data.revision()!=revision || mode(pos)!=Mode.STOPPED) return false;
        send(pos,command);
        return true;
    }

    public Score score(BlockPos pos) { return pos.equals(editing) ? score : null; }
    public String error() { return System.currentTimeMillis()<errorUntil ? error : ""; }
    public Mode mode(BlockPos pos) {
        var c=clocks.get(pos.asLong());
        return c==null ? Mode.STOPPED : c.transport.mode();
    }
    public int position(BlockPos pos) {
        var c=clocks.get(pos.asLong());
        return c==null ? 0 : c.frame(System.currentTimeMillis()).position();
    }
    public static double stageSeconds(long pos,double fallback) {
        var s=StageClient.show();
        var clock=s==null ? null : s.clocks.get(pos);
        return clock==null ? fallback : clock.frame(System.currentTimeMillis()).position()*.001;
    }

    void tick(Object next) {
        if (world!=null && world!=next) {
            clocks.clear();
            editing=null;
            score=null;
            error="";
        }
        world=next;
        if (!clocks.isEmpty()) {
            long now=System.currentTimeMillis();
            clocks.values().removeIf(p->now-p.seen()>5000);
        }
    }

    void receive(StageSignal msg) {
        long pos=msg.session().getLeastSignificantBits();
        boolean editor=editing!=null && editing.asLong()==pos;
        if (msg.kind()==SHOW_ERROR) {
            if (editor && msg.body().length()<=80) {
                error=msg.body();
                errorUntil=System.currentTimeMillis()+3500;
            }
            return;
        }
        boolean state=msg.kind()==SHOW_STATE;
        if (state && !editor) return;
        try {
            String[] f=msg.body().split("\\|",-1);
            if (f.length!=(state ? 7 : 6)) return;
            var clock=new Transport(Mode.valueOf(f[0]),Integer.parseInt(f[1]),Long.parseLong(f[2]));
            int duration=Integer.parseInt(f[3]);
            boolean loop=f[4].equals("1");
            long server=Long.parseLong(f[5]), now=System.currentTimeMillis();
            if (server<0 || server<now-86_400_000L || server>now+86_400_000L) return;
            clock.frame(duration,loop,server);
            if (state) {
                Program program=Program.decode(f[6]);
                if (program.duration()!=duration || program.loop()!=loop) return;
                score=new Score(msg.session().getMostSignificantBits(),program);
            }
            if (clock.mode()==Mode.STOPPED) clocks.remove(pos);
            else if (clocks.containsKey(pos) || clocks.size()<128 || editor)
                clocks.put(pos,new Pulse(clock,duration,loop,now-server,now));
        } catch (IllegalArgumentException ignored) {}
    }
}
