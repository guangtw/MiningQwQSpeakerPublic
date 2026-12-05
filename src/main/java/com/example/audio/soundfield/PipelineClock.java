package com.example.audio.soundfield;

/** 管线主时钟：唯一 sample 推进（禁止每音箱独立解码时钟）。 */
public final class PipelineClock {
    private volatile float sampleRate = 44100f;
    private volatile long sampleIndex;
    private volatile long seekBaseSamples;
    private volatile boolean paused;
    private volatile boolean running;

    public void reset(float sampleRate) {
        this.sampleRate = sampleRate > 0 ? sampleRate : 44100f;
        this.sampleIndex = 0L;
        this.seekBaseSamples = 0L;
        this.paused = false;
        this.running = false;
    }

    public void start() {
        running = true;
        paused = false;
    }

    public void stop() {
        running = false;
        paused = false;
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
    }

    public boolean isPaused() {
        return paused;
    }

    public boolean isRunning() {
        return running;
    }

    public float getSampleRate() {
        return sampleRate;
    }

    public void advance(int frames) {
        if (frames <= 0 || paused || !running) {
            return;
        }
        sampleIndex += frames;
    }

    public void noteSeekSamples(long absoluteSamples) {
        seekBaseSamples = Math.max(0L, absoluteSamples);
        sampleIndex = 0L;
    }

    public void noteSeekMs(long absoluteMs) {
        noteSeekSamples((long) (Math.max(0L, absoluteMs) * 0.001 * sampleRate));
    }

    public long getSampleIndex() {
        return sampleIndex;
    }

    public long getAbsoluteSamples() {
        return seekBaseSamples + sampleIndex;
    }

    public long getAbsoluteMs() {
        if (sampleRate <= 0f) {
            return 0L;
        }
        return (long) (getAbsoluteSamples() * 1000.0 / sampleRate);
    }
}
