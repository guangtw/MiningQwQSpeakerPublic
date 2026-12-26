package com.example.client;

import com.example.audio.StageEnvelope;
import com.example.block.LightCue;

import java.util.HashMap;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/** Per-console palette, sampled once per new cover on the render thread. */
public final class StageColors {
    public record Palette(int main,int accent) {}
    private static final Map<Long,StageColors> venues = new HashMap<>();
    private String url;
    private Palette from, to;
    private long changed, retry;

    public static void clear() { venues.clear(); }

    public static void track(long source, String url) {
        if (venues.size()>128) venues.clear();
        var state=venues.computeIfAbsent(source,k->new StageColors());
        if (!url.equals(state.url)) {
            state.url=url;
            state.retry=0;
        }
    }

    private static int channel(int a,int b,float t) {
        return Math.round((a&255)*(1-t)+(b&255)*t);
    }

    public static int blend(int a,int b,float t) {
        return channel(a>>16,b>>16,t)<<16 | channel(a>>8,b>>8,t)<<8 | channel(a,b,t);
    }

    public static Palette extract(IntUnaryOperator pixels) {
        int[] score=new int[12],rs=new int[12],gs=new int[12],bs=new int[12];
        for (int i=0;i<256;i++) {
            int pixel=pixels.applyAsInt(i);
            if ((pixel>>>24)<64) continue;
            int r=pixel>>16&255,g=pixel>>8&255,b=pixel&255;
            int max=Math.max(r,Math.max(g,b)), min=Math.min(r,Math.min(g,b)), sat=max-min;
            if (max<48 || sat<30) continue;
            double hue=max==r ? (g-b)/(double)sat : max==g ? 2+(b-r)/(double)sat : 4+(r-g)/(double)sat;
            int bucket=Math.floorMod((int)Math.round(2*hue),12);
            score[bucket]+=sat;
            rs[bucket]+=r*sat;
            gs[bucket]+=g*sat;
            bs[bucket]+=b*sat;
        }
        int first=0,second=-1;
        for(int i=1;i<12;i++) if(score[i]>score[first]) first=i;
        if (score[first]==0) return null;
        for(int i=0;i<12;i++) {
            int d=Math.abs(first-i);
            if (d>=3 && d<=9 && score[i]>score[first]/18 && (second<0 || score[i]>score[second])) second=i;
        }
        int main=color(rs[first],gs[first],bs[first]);
        return new Palette(main,second<0 ? (main>>>8 | (main&255)<<16) : color(rs[second],gs[second],bs[second]));
    }

    private static int color(int r,int g,int b) {
        double scale=246.0/Math.max(r,Math.max(g,b));
        return (int)(r*scale)<<16 | (int)(g*scale)<<8 | (int)(b*scale);
    }

    private int current(int variant,int fallback,long now) {
        if (to==null && from==null) return fallback;
        int a=from==null ? fallback : variant==1 ? from.main : from.accent;
        int b=to==null ? fallback : variant==1 ? to.main : to.accent;
        return blend(a,b,Math.clamp((now-changed)/800000000f,0,1));
    }

    public static int tint(long source,int variant,int fallback) {
        if(variant==0) return fallback;
        StageColors state=venues.get(source);
        if(state==null) return fallback;
        long now=System.nanoTime();
        if (state.retry!=Long.MAX_VALUE && now>=state.retry) {
            state.retry=now+500000000L;
            var art=state.url.isBlank() ? null : AlbumArtCache.getInstance().getOrLoad(state.url);
            var image=art==null ? null : art.texture().getImage();
            if (image!=null || state.url.isBlank()) {
                state.from=state.to;
                state.to=image==null ? null : extract(i->image.getColorArgb((i%16)*image.getWidth()/16,(i/16)*image.getHeight()/16));
                state.changed=now;
                state.retry=Long.MAX_VALUE;
            }
        }
        return state.current(variant,fallback,now);
    }

    public static LightCue.Frame frame(long source,LightCue cue,double seconds) {
        float pulse=!cue.follows() ? 0 : cue.band()==LightCue.VOCAL
                ? com.example.stagelink.MicClient.vocal(source) : StageEnvelope.read(source,cue.band());
        boolean step=cue.chasing();
        var base=cue.frame(com.example.stagelink.ShowClient.stageSeconds(source,seconds),step ? 1 : pulse);
        float gain=base.gain();
        if (step) {
            int index=cue.beatIndex();
            boolean active=Math.max(0,StageEnvelope.beats(source)-1)%cue.count()==index;
            gain=cue.level()*.01f*(active ? .55f+.45f*pulse : .08f);
        }
        return new LightCue.Frame(tint(source,cue.palette(),base.rgb()),gain,base.pan());
    }
}
