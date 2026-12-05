package com.example.audio.soundfield.dsp;

import com.example.audio.soundfield.ListenerState;
import com.example.audio.soundfield.propagation.WallReturnSolver.Return;
import java.util.Arrays;
import java.util.List;

/** One source history with six independently coloured and panned wall returns. */
public final class SpecularEchoes {
    private float[] history;
    private int mask, write, valid;
    private final int[] delay = new int[6], oldDelay = new int[6], activeFaces = new int[6];
    private final float[] left = new float[6], right = new float[6], goalL = new float[6], goalR = new float[6];
    private final float[] stepL = new float[6], stepR = new float[6], low = new float[6], treble = new float[6];
    private float rate, lowCoeff, phase, step;
    private int count;

    public void configure(float sampleRate) {
        rate = sampleRate;
        int capacity = Integer.highestOneBit((int)(sampleRate * 0.38) + 2) << 1;
        history = new float[capacity];
        mask = capacity - 1;
        lowCoeff = (float)Math.exp(-2.0 * Math.PI * 1700.0 / rate);
        clear();
    }

    public void clear() {
        valid = write = count = 0;
        Arrays.fill(delay,0);
        Arrays.fill(low,0);
        Arrays.fill(left,0);
        Arrays.fill(right,0);
    }

    public void prepare(List<Return> paths, ListenerState ear, int frames) {
        Arrays.fill(goalL,0);
        Arrays.fill(goalR,0);
        System.arraycopy(delay,0,oldDelay,0,6);
        if (ear != null && ear.valid && !paths.isEmpty()) {
            double yaw = Math.toRadians(ear.yawDeg);
            double rx = -Math.cos(yaw), rz = -Math.sin(yaw);
            for (Return path : paths) {
                int i = path.face();
                double dx = path.x()-ear.x, dy = path.y()-ear.y, dz = path.z()-ear.z;
                double pan = (dx*rx + dz*rz) / Math.max(0.01, Math.sqrt(dx*dx+dy*dy+dz*dz));
                goalL[i] = (float)(path.amplitude()*Math.sqrt(1.0-0.85*pan));
                goalR[i] = (float)(path.amplitude()*Math.sqrt(1.0+0.85*pan));
                treble[i] = path.treble();
                delay[i] = Math.clamp(Math.round(rate * path.seconds()),1,mask);
                if (oldDelay[i] == 0) oldDelay[i] = delay[i];
            }
        }
        phase = 0;
        step = 1f / frames;
        float slew = (float)-Math.expm1(-frames/(0.045*rate)) * step;
        count = 0;
        for (int i=0; i<6; i++) {
            if (goalL[i]+goalR[i]+left[i]+right[i] < 1e-6f) {
                left[i] = right[i] = low[i] = 0;
                continue;
            }
            activeFaces[count++] = i;
            stepL[i] = (goalL[i]-left[i])*slew;
            stepR[i] = (goalR[i]-right[i])*slew;
        }
        if (count == 0) valid = 0;
    }

    public void process(float input, float[] stereo) {
        float l=0, r=0;
        if (count > 0) {
            for (int j=0;j<count;j++) {
                int i=activeFaces[j];
                float x = delay[i] <= valid ? history[(write-delay[i]) & mask] : 0;
                if (oldDelay[i] != delay[i]) {
                    float a = oldDelay[i] <= valid ? history[(write-oldDelay[i]) & mask] : 0;
                    x = a + phase*(x-a);
                }
                float filtered = x + lowCoeff*(low[i]-x);
                low[i] = Math.abs(filtered) < 1e-24f ? 0f : filtered;
                float coloured = low[i] + treble[i]*(x-low[i]);
                left[i] += stepL[i];
                right[i] += stepR[i];
                l += coloured*left[i];
                r += coloured*right[i];
            }
            history[write] = input;
            write = (write+1) & mask;
            valid = Math.min(mask,valid+1);
            phase += step;
        }
        stereo[0]=l;
        stereo[1]=r;
    }
}
