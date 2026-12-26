package com.example.stagelink;

import java.util.Arrays;

/** Conservative speech cleanup. Complementary bands sum to the dry sample at unity gain.
 * No look-ahead queue. Learn quiet intervals separately so fan noise does not gate syllables. */
final class VoiceDenoiser {
    private static final int BLOCK=240;
    private static final float[] poles={pole(180),pole(520),pole(1500),pole(3600),pole(8000)};
    private static float pole(int hz) { return (float)(1-Math.exp(-2*Math.PI*hz/48000.0)); }
    private final float[] state=new float[5], filtered=new float[5];
    private final float[] gain=new float[6], floor=new float[6], power=new float[6];
    private final float[] min=new float[6], previous=new float[6];
    private final float[][] bands=new float[6][BLOCK];
    private int blocks;
    VoiceDenoiser() {
        Arrays.fill(gain,1f);
        Arrays.fill(floor,1e-7f);
        Arrays.fill(min,Float.MAX_VALUE);
        Arrays.fill(previous,Float.MAX_VALUE);
    }

    void process(byte[] mono) {
        for (int start=0;start+BLOCK*2<=mono.length;start+=BLOCK*2) {
            for(int i=0;i<BLOCK;i++) {
                int offset=start+i*2;
                float x=((mono[offset]&255)+(mono[offset+1]<<8))/32768f;
                float low=0;
                for (int b=0;b<poles.length;b++) {
                    state[b]+=poles[b]*(x-state[b]);
                    filtered[b]+=poles[b]*(state[b]-filtered[b]);
                    bands[b][i]=filtered[b]-low;
                    low=filtered[b];
                }
                bands[5][i]=x-low;
            }
            for (int b=0;b<6;b++) {
                float[] row=bands[b];
                float p=0;
                for (float x:row) p+=x*x;
                p/=BLOCK;
                power[b]=blocks==0 ? p : power[b]+.23f*(p-power[b]);
                min[b]=Math.min(min[b],power[b]);
                float quiet=Math.min(.000028f,Math.min(min[b],previous[b]));
                // Fast acquisition, then only quiet intervals can raise the noise estimate.
                floor[b]+=(quiet<floor[b] ? .09f : blocks<160 ? .04f : .004f)*(quiet-floor[b]);
                float signal=Math.max(p,power[b]);
                float openness=Math.clamp((signal/(floor[b]+1e-10f)-1.25f)*.24f,0f,1f);
                float target=.28f+.72f*openness;
                float coeff=target>gain[b] ? .014f : .00039f;
                for(int i=0;i<BLOCK;i++) {
                    gain[b]+=coeff*(target-gain[b]);
                    row[i]*=gain[b];
                }
            }
            if (++blocks%120==0) {
                System.arraycopy(min,0,previous,0,6);
                Arrays.fill(min,Float.MAX_VALUE);
            }
            for(int i=0;i<BLOCK;i++) {
                float sample=0;
                for(float[] row:bands) sample+=row[i];
                int v=Math.clamp(Math.round(sample*32768),-32768,32767);
                mono[start+2*i]=(byte)v;
                mono[start+2*i+1]=(byte)(v>>8);
            }
        }
    }
}
