package com.example.stagelink;

/**
 * Four 7-bit channel faders and four 7-bit input meters. A meter of zero is
 * disconnected, 1 is connected but silent. No audio or performer identifiers.
 */
public record MicMeter(int gains, int inputs, int master) {
    private static final int MASK = 0x0fff_ffff;
    public static final int UNITY = 0x0c99_3264;
    public static final MicMeter IDLE = new MicMeter(UNITY, 0, 100);

    public static long pack(int gains, int inputs) {
        return (long)(inputs & MASK) << 28 | (gains & MASK);
    }

    public static MicMeter unpack(long value, int master) {
        return new MicMeter((int)value & MASK, (int)(value >>> 28) & MASK, master);
    }

    static int channel(int value, int index) {
        return value >>> (index * 7) & 127;
    }

    public int gain(int i) {
        return Math.clamp(i == 4 ? master : channel(gains, i), 0, 100);
    }

    public boolean connected(int i) { return i == 4 ? inputs != 0 : channel(inputs, i) != 0; }
    public int level(int i) { return Math.clamp(channel(inputs, i) - 1, 0, 100); }

    public int bus(boolean afterMaster) {
        int peak = 0;
        for (int i = 0; i < 4; i++) peak = Math.max(peak, level(i) * gain(i) / 100);
        return afterMaster ? peak * gain(4) / 100 : peak;
    }

    /** Animate only local indicators. Never delay a real mute or the audio path. */
    record Motion(MicMeter start, MicMeter target, long stamp) {
        MicMeter at(long now) {
            float age = Math.max(0, (now - stamp) / 1_000_000f);
            if (age >= 800) return new MicMeter(target.gains, 0, target.master);
            if (age >= 210 && age <= 400) return target;
            int levels = 0, sliders = 0;
            for (int i = 0; i < 4; i++) {
                if (target.connected(i)) {
                    int a = start.level(i), b = target.level(i);
                    float meter = animate(a, b, age, b > a ? 58 : 210);
                    meter *= Math.min(1f, (800-age) / 400);
                    levels |= (1 + Math.round(meter)) << (7*i);
                }
                sliders |= animate(start.gain(i), target.gain(i), age, 125) << (7*i);
            }
            return new MicMeter(sliders, levels, animate(start.gain(4), target.gain(4), age, 125));
        }

        private static int animate(int a, int b, float elapsed, float duration) {
            float t = Math.min(1, elapsed/duration);
            return Math.round(a + (b - a) * t*t*(3-2*t));
        }
    }
}
