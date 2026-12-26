package com.example.audio.soundfield.dsp;

/**
 * Programme calibration, independent of the listener and the head-related delays.
 * Both taps read the same ring at the programme rate. Sliding the read head would
 * transpose a sustained note, even if neither the cabinet nor the listener moved.
 * Audio thread only.
 */
public final class SpeakerAlignment {
    private final FractionalDelay line;
    private final float sampleRate;
    private final int length;
    private boolean bound;
    private float requested, destination;
    private int elapsed;

    public SpeakerAlignment(float sampleRate, FractionalDelay line) {
        this.line = line;
        this.sampleRate = sampleRate;
        length = Math.max(2, Math.round(0.025f * sampleRate));
    }

    /** A newly bound cabinet has no previous programme to blend from. */
    public void target(float milliseconds) {
        float samples = Float.isFinite(milliseconds) ? (float) (sampleRate * (double) milliseconds / 1000) : 0;
        requested = Math.clamp(samples, 1f, line.maxDelaySamples());
        if (!bound) {
            line.setDelaySamples(requested);
            bound = true;
        }
    }

    public float process(float input) {
        if (elapsed == 0) {
            if (line.getDelaySamples() == requested) return line.process(input);
            destination = requested;
        }
        // Finish this pair before starting another. A drag may replace the pending
        // destination every block, but must never restart or jump the current mix.
        float t = ++elapsed / (float) length;
        float output = line.crossfade(input, destination, t * t * (3 - 2 * t));
        if (elapsed == length) {
            line.setDelaySamples(destination);
            elapsed = 0;
        }
        return output;
    }

    public void clear() {
        line.clear();
        bound = false;
        elapsed = 0;
        requested = 0;
        line.setDelaySamples(0);
    }
}
