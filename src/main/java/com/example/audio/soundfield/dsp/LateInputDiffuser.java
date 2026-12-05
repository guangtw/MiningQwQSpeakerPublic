package com.example.audio.soundfield.dsp;

import java.util.Arrays;

/** Four short feed-forward signed impulse trains. No repeating feedback period or moving read heads. */
final class LateInputDiffuser {
    private static final float[][] TIMES_MS = {
            {0.00f, 7.73f, 18.47f, 22.13f, 33.59f, 41.03f, 48.61f, 59.17f},
            {1.93f, 11.29f, 14.87f, 27.41f, 32.03f, 43.19f, 52.37f, 55.73f},
            {3.31f, 9.17f, 19.93f, 25.07f, 30.71f, 38.53f, 46.07f, 56.89f},
            {5.11f, 12.83f, 16.09f, 23.89f, 35.57f, 39.79f, 50.23f, 58.09f}
    };
    private final int[][] offsets = new int[4][8];
    private final float[] streams = new float[4];
    private float[] history;
    private int mask, write;

    void configure(float rate) {
        int capacity = Integer.highestOneBit((int)(0.061f * rate)+1) << 1;
        history = new float[capacity];
        mask = capacity-1;
        for (int row=0; row<4; row++) {
            for (int i=0; i<8; i++) offsets[row][i] = Math.round(TIMES_MS[row][i]*0.001f*rate);
        }
        clear();
    }

    void clear() {
        Arrays.fill(history,0f);
        Arrays.fill(streams,0f);
        write=0;
    }

    void push(float input, boolean diffuse) {
        history[write]=input;
        if (diffuse) {
            for (int row=0; row<4; row++) {
                int[] d=offsets[row];
                float a = history[(write-d[0])&mask] + history[(write-d[1])&mask]
                        - history[(write-d[2])&mask] + history[(write-d[3])&mask];
                float b = history[(write-d[4])&mask] - history[(write-d[5])&mask]
                        - history[(write-d[6])&mask] + history[(write-d[7])&mask];
                streams[row]=(a + ((row&1)==0 ? b : -b))*0.35355339f;
            }
        }
        write=(write+1)&mask;
    }

    float drive(int line, float direct, float amount) {
        float scattered = streams[line & 3];
        if ((line & 4)!=0) scattered = -scattered;
        return direct + amount * (scattered-direct);
    }
}
