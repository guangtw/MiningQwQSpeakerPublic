package com.example.stagelink;

import com.example.audio.soundfield.MicDucking;
import com.example.audio.ClientConcertAudioManager;
import com.example.audio.soundfield.SoundfieldEngine;
import com.example.audio.soundfield.SoundfieldMixCoordinator;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;

/** One unidirectional transport. 20 ms little-endian mono frames, no disk cache. */
final class MicPipe {
    private final ArrayBlockingQueue<byte[]> outbound=new ArrayBlockingQueue<>(3);
    private final BlockPos desk;
    private Set<BlockPos> boxes=Set.of();
    private final byte[] stereo=new byte[3840];
    private SoundfieldMixCoordinator.Handle handle;
    private float target,gain;
    private MicDucking ducking=MicDucking.SPEECH;
    private volatile boolean closed;
    volatile int level;
    private static final byte[] SILENCE=new byte[1920];

    MicPipe(BlockPos desk) { this.desk=desk; }

    void push(byte[] pcm) {
        if(closed) return;
        if(!outbound.offer(pcm)) {
            outbound.poll();
            outbound.offer(pcm);
        }
    }

    byte[] pull() throws IOException {
        try {
            byte[] data=outbound.poll(22,TimeUnit.MILLISECONDS);
            return data==null || closed ? SILENCE : data;
        } catch(InterruptedException e) { throw new IOException(e); }
    }

    synchronized void route(String body) {
        var route=body.split(";",2);
        if(route.length==2 && !route[1].matches("[0-2]")) return;
        String[] parts=route[0].split(",");
        if(parts.length<3 || parts.length>514) return;
        var set=new HashSet<BlockPos>();
        for(int i=2;i<parts.length;i++) set.add(BlockPos.fromLong(Long.parseLong(parts[i])));
        target=Math.clamp(Integer.parseInt(parts[0]),0,100)*Math.clamp(Integer.parseInt(parts[1]),0,100)*.0001f;
        boxes=Set.copyOf(set);
        ducking=MicDucking.fromId(route.length==2 ? route[1].charAt(0)-'0' : 0);
        if(handle!=null) handle.setDucking(ducking);
    }

    synchronized void refresh(Map<BlockPos,BlockPos> patch) {
        if(boxes.isEmpty() || closed) return;
        var owner=ClientConcertAudioManager.getInstance().micOwner(desk,boxes);
        if(handle!=null && !handle.owner().equals(owner)) {
            SoundfieldEngine.get().endSession(handle);
            handle=null;
        }
        if(handle==null) {
            handle=SoundfieldEngine.get().beginMicrophone(owner);
            if (handle!=null) handle.setDucking(ducking);
        }
        for(var box:boxes) patch.put(box,desk);
    }

    synchronized void receive(byte[] pcm) {
        if(closed || handle==null) return;
        int peak=0;
        for(int i=0;i<1920;i+=2) {
            int sample=(pcm[i+1]<<8)|(pcm[i]&255);
            peak=Math.max(peak,Math.abs(sample));
            gain+=(target-gain)*.003f;
            int v=Math.round(sample*gain);
            stereo[i*2]=stereo[i*2+2]=(byte)v;
            stereo[i*2+1]=stereo[i*2+3]=(byte)(v>>8);
        }
        level=Math.min(100,peak*100/32768);
        SoundfieldEngine.get().processPcm(handle,stereo,960,boxes);
    }

    synchronized void close() {
        closed=true;
        outbound.clear();
        if(handle!=null) SoundfieldEngine.get().endSession(handle);
        handle=null;
    }
}
