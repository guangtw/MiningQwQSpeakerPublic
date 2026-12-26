package com.example.stagelink;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Local, optional acoustic echo canceller for the console's own speaker mix.
 * The output worker only writes into a ring. Delay search, adaptation and double-talk
 * protection run on the microphone worker. There is no loopback recording or file.
 */
public final class SpeakerEcho implements AutoCloseable {
    private static final AtomicReference<SpeakerEcho> active=new AtomicReference<>();
    private static final int RATE=48000, FRAME=960, HISTORY=3*FRAME, MASK=32767;
    private static final int SEARCH=15*FRAME, DECIMATE=6, TAPS=224, PRE=24;
    private final float[] ring=new float[MASK+1];
    private volatile long available;
    private double phase;
    private float last;
    private int sourceRate;
    private final float[] mic=new float[HISTORY], decimated=new float[HISTORY/DECIMATE];
    private final float[] far=new float[(HISTORY+SEARCH)/DECIMATE];
    private final float[] coeff=new float[TAPS], candidate=new float[TAPS], residual=new float[FRAME];
    private int count,confidence,stable;
    private long cursor=-1,delay=-1,lastEnd;
    private float blend;

    void start() { active.set(this); }
    @Override public void close() { active.compareAndSet(this,null); }

    /** Called only for bytes accepted by the device, in the order written. */
    public static void reference(byte[] stereo,int offset,int bytes,float rate) {
        var echo=active.get();
        if (echo!=null) echo.offer(stereo,offset,bytes,Math.round(rate));
    }

    void offer(byte[] data,int offset,int bytes,int rate) {
        if (rate<8000 || rate>192000 || offset<0 || bytes<4 || bytes>data.length-offset) return;
        long end=available;
        if (rate!=sourceRate) { sourceRate=rate;phase=0;last=0; }
        for (int i=offset;i+3<offset+bytes;i+=4) {
            float next=((data[i]&255)+(data[i+1]<<8)+(data[i+2]&255)+(data[i+3]<<8))*(1f/65536);
            phase+=RATE;
            while (phase>=rate) {
                phase-=rate;
                ring[(int)end++ & MASK]=next+(last-next)*(float)(phase/RATE);
            }
            last=next;
        }
        available=end;
    }

    private float at(long pos) { return ring[(int)pos & MASK]; }

    /** Find a robust bulk delay first, then align to the nearest individual sample. */
    private void locate(long lastSample) {
        int groups=HISTORY/DECIMATE;
        long begin=lastSample-HISTORY-SEARCH;
        if (begin<0 || available-begin>MASK-FRAME) return;
        double nearEnergy=1e-6;
        for(int i=0;i<groups;i++) {
            float sum=0;
            for(int j=0;j<DECIMATE;j++) sum+=mic[i*DECIMATE+j];
            decimated[i]=sum;
            nearEnergy+=sum*sum;
        }
        for(int i=0;i<far.length;i++) {
            float sum=0;
            for(int j=0;j<DECIMATE;j++) sum+=at(begin+(long)i*DECIMATE+j);
            far[i]=sum;
        }
        double best=0,power=1e-6;
        for(int i=0;i<groups;i++) power+=far[i]*far[i];
        int offset=-1;
        for(int k=0;k+groups<=far.length;k++) {
            if (k>0) power+=far[k+groups-1]*far[k+groups-1]-far[k-1]*far[k-1];
            if (power<.001) continue;
            double dot=0;
            for(int i=0;i<groups;i++) dot+=far[k+i]*decimated[i];
            double value=dot*dot/(power*nearEnergy);
            if (value>best) { best=value;offset=k*DECIMATE; }
        }
        if (best<.095 || offset<0) { confidence=0;return; }
        best=0;
        double scale=0,raw=1e-7;
        long start=0;
        for(float x:mic) raw+=x*x;
        for(int k=Math.max(0,offset-DECIMATE);k<=Math.min(SEARCH,offset+DECIMATE);k++) {
            double dot=0,norm=1e-7;
            for(int n=0;n<HISTORY;n++) {
                double sample=at(begin+k+n);
                dot+=sample*mic[n];
                norm+=sample*sample;
            }
            double value=dot*dot/(norm*raw);
            if (value>best) { best=value;scale=dot/norm;start=begin+k; }
        }
        if (best<.055 || Math.abs(scale)>2.5) { confidence=0;return; }
        long found=cursor-HISTORY-start;
        if (found<PRE || found>MASK-HISTORY-TAPS) return;
        if (delay<0 || Math.abs(found-delay)>8) {
            Arrays.fill(coeff,0);
            coeff[PRE]=(float)scale;
            stable=0;
            delay=found;
        } else if (delay!=found && best>.48) {
            // Follow slow input/output clock drift without relearning the reflection path.
            delay=found;
        }
        confidence=best>.29 ? 2 : 1;
    }

    void process(byte[] mono) {
        if (mono.length!=FRAME*2) return;
        long end=available;
        if (end==lastEnd) { cursor=-1;return; }
        lastEnd=end;
        if (cursor<0 || Math.abs(end-cursor-FRAME)>FRAME*4L) {
            cursor=end-FRAME;
            delay=-1;
            count=0;
            blend=0;
            confidence=0;
        }
        cursor+=FRAME;
        System.arraycopy(mic,FRAME,mic,0,HISTORY-FRAME);
        for(int i=0;i<FRAME;i++) mic[HISTORY-FRAME+i]=((mono[2*i]&255)+(mono[2*i+1]<<8))/32768f;
        count++;
        if (count>=3 && (count%6==0 || count==3)) locate(end);
        long ref=cursor-FRAME-delay+PRE;
        if (delay<0 || ref<TAPS || end-ref>MASK-TAPS-FRAME || ref+FRAME>end) return;

        System.arraycopy(coeff,0,candidate,0,TAPS);
        double norm=.001;
        for(int j=0;j<TAPS;j++) { float x=at(ref-j);norm+=x*x; }
        double original=1e-7,remaining=1e-7,predicted=1e-7,correlation=0;
        boolean locked=stable>=6;
        float step=locked ? 0 : confidence==2 ? .24f : confidence==1 ? .035f : 0;
        for(int i=0;i<FRAME;i++) {
            float dry=mic[HISTORY-FRAME+i];
            int pos=(int)ref+i;
            float estimate=0;
            for(int j=0;j<TAPS;j++) estimate+=candidate[j]*ring[(pos-j)&MASK];
            float err=dry-estimate;
            original+=dry*dry;
            remaining+=err*err;
            predicted+=estimate*estimate;
            correlation+=dry*estimate;
            residual[i]=err;
            if (step>0 && norm>.0011) {
                float rate=(float)(step*err/norm);
                for(int j=0;j<TAPS;j++) candidate[j]+=rate*ring[(pos-j)&MASK];
            }
            float tail=at(pos-TAPS+1),head=at(pos+1L);
            norm+=head*head-tail*tail;
        }
        // Freeze coefficients during near-end speech. Never substitute an amplified residual.
        double similarity=correlation/Math.sqrt(original*predicted);
        boolean doubleTalk=locked && predicted>1e-5 && remaining>predicted*.3 &&
                remaining<original*1.025 && correlation>predicted*.25;
        boolean valid=doubleTalk || remaining<original*.994 && similarity>.16;
        if (!locked && valid && confidence>0 && similarity>.45 && remaining<original*.88)
            System.arraycopy(candidate,0,coeff,0,TAPS);
        if (predicted>1e-5 && !doubleTalk)
            stable=valid && remaining<original*.0008 ? Math.min(10,stable+1) : Math.max(0,stable-2);
        float target=doubleTalk ? 1 : valid ? Math.clamp((float)(similarity*2.6-.35),0f,1f) : 0;
        if (!valid && remaining>original*1.35) { blend=0;return; }
        for(int i=0;i<FRAME;i++) {
            blend+=(target-blend)*.013f;
            float dry=mic[HISTORY-FRAME+i];
            int out=Math.clamp(Math.round((dry+(residual[i]-dry)*blend)*32768),-32768,32767);
            mono[i*2]=(byte)out;
            mono[i*2+1]=(byte)(out>>8);
        }
    }
}
