package com.example.audio.soundfield.dsp;

import com.example.audio.soundfield.propagation.RoomEstimate;
import net.minecraft.util.math.Direction;
import java.util.Arrays;

/** Listener-centred first-order returns from six wall orientations, on one shared delay line. */
public final class DirectionalEarlyReflections {
    private static final Direction[] FACES = Direction.values();
    private float[] history = new float[0];
    private int write;
    private final int[] delay = new int[6], previous = new int[6];
    private final float[] left = new float[6], right = new float[6];
    private final float[] stepL = new float[6], stepR = new float[6];
    private float fade, fadeStep;
    private boolean running;

    public void configure(float rate) {
        int capacity = Integer.highestOneBit((int)(rate * 0.15) + 1) << 1;
        history = new float[capacity];
        clear();
    }

    public void clear() {
        Arrays.fill(history, 0);
        Arrays.fill(left, 0);
        Arrays.fill(right, 0);
        Arrays.fill(delay, 0);
        running = false;
        write = 0;
    }

    /** Crossfade fixed read positions over a block, so changing wall distance does not bend pitch. */
    public void prepare(RoomEstimate room, float yaw, float rate, int frames) {
        double rx = -Math.cos(Math.toRadians(yaw)), rz = -Math.sin(Math.toRadians(yaw));
        float follow = (float) -Math.expm1(-frames / (0.035 * rate));
        running = false;
        fade = 0;
        fadeStep = 1f / frames;
        for (Direction face : FACES) {
            int i = face.ordinal();
            float weight = room.wallEnergy[i];
            double pan = -(face.getOffsetX() * rx + face.getOffsetZ() * rz);
            // A single strong wall can localize; multiple surfaces share a bounded return.
            float targetL = weight * (float)Math.sqrt(1.0 - 0.78 * pan);
            float targetR = weight * (float)Math.sqrt(1.0 + 0.78 * pan);
            stepL[i] = (targetL - left[i]) * follow / frames;
            stepR[i] = (targetR - right[i]) * follow / frames;
            previous[i] = delay[i];
            if (weight > 0f) {
                delay[i] = Math.clamp(Math.round(room.wallDelaySec[i] * rate), 1, history.length - 1);
                if (previous[i] == 0) previous[i] = delay[i];
            }
            running |= weight > 0f || left[i] + right[i] > 1e-5f;
        }
    }

    public void process(float input, float[] out) {
        int mask = history.length - 1;
        history[write] = input;
        float l = 0f, r = 0f;
        if (running) {
            for (int i = 0; i < delay.length; i++) {
                left[i] += stepL[i];
                right[i] += stepR[i];
                float a = history[(write - previous[i]) & mask];
                float b = history[(write - delay[i]) & mask];
                float sample = a + fade * (b - a);
                l += sample * left[i];
                r += sample * right[i];
            }
        }
        write = (write + 1) & mask;
        fade += fadeStep;
        out[0] = l;
        out[1] = r;
    }
}
