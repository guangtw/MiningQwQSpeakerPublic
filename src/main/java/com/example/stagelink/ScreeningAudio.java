package com.example.stagelink;

import com.example.audio.ClientConcertAudioManager;
import com.example.audio.StageEnvelope;
import com.example.audio.soundfield.SoundfieldEngine;
import com.example.audio.soundfield.SoundfieldMixCoordinator;
import net.minecraft.util.math.BlockPos;

import java.util.Map;

/** 48 kHz stereo, twenty milliseconds per packet. No direct browser output, recording or cache. */
final class ScreeningAudio {
    static final int BYTES = 960 * 4;
    private final StageEnvelope meter;
    private Screening.Patch routing;
    private SoundfieldMixCoordinator.Handle handle;
    private float gain;
    private boolean closed, silent, held;
    private long lastPcm;
    private volatile int delay;
    volatile int level;

    ScreeningAudio(Screening.Patch patch) {
        routing = patch;
        meter = new StageEnvelope(patch.console().asLong(), true);
    }

    synchronized void hold(boolean pause) {
        if (held == pause) return;
        held=pause;
        if (held) {
            lastPcm=0;
            if (handle!=null) SoundfieldEngine.endSessionIfPresent(handle);
            handle=null;
            gain=level=delay=0;
        }
    }

    synchronized void disableMonitor() { silent = true; }

    synchronized void route(Screening.Patch patch) {
        if (patch.console().equals(routing.console())) routing = patch;
    }

    int delayMs() { return delay; }

    synchronized void refresh(Map<BlockPos,BlockPos> patch) {
        if (closed) return;
        var speakers = routing.speakers();
        var owner = ClientConcertAudioManager.getInstance().micOwner(routing.console(), speakers);
        int queued = handle == null ? -1 : SoundfieldEngine.get().queuedMs(handle);
        boolean active = !speakers.isEmpty() && lastPcm != 0 && System.nanoTime() - lastPcm < 550_000_000L;
        if (handle != null && (!active || queued < 0 || !handle.owner().equals(owner))) {
            SoundfieldEngine.endSessionIfPresent(handle);
            handle = null;
            gain = 0;
        }
        if (!active) { level = delay = 0; return; }
        if (handle == null) handle = SoundfieldEngine.get().beginScreening(owner);
        for (var box : speakers) patch.put(box, routing.console());
        // Worklet block plus device/mix queue. Real path flight time is part of the room.
        int target = Math.clamp(24 + Math.max(0,queued), 35, 220);
        delay = delay == 0 ? target : (7 * delay + target + 4) / 8;
    }

    synchronized void receive(byte[] data) {
        if (closed || silent || held || data.length != BYTES) return;
        lastPcm = System.nanoTime();
        if (handle == null) return;
        float target = .01f * routing.volume();
        int peak = 0;
        for (int i=0;i<BYTES;i+=4) {
            gain += (target - gain) * .003f;
            for (int j=i;j<i+4;j+=2) {
                int sample = (data[j+1] << 8) | (data[j] & 255);
                peak = Math.max(peak, Math.abs(sample));
                int v = Math.round(sample * gain);
                data[j] = (byte)v;
                data[j+1] = (byte)(v >> 8);
            }
        }
        level = Math.min(100, peak * 100 / 32768);
        meter.feed(data,960,48000);
        SoundfieldEngine.get().processPcm(handle,data,960,routing.speakers());
    }

    synchronized void close() {
        closed = true;
        if (handle != null) SoundfieldEngine.endSessionIfPresent(handle);
        handle = null;
        meter.close();
    }
}
