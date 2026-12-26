package com.example.client.render;

import com.example.MiningQwQMod;
import com.example.audio.StageCefAudioBridge;
import com.example.client.StageBrowserHub;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;

/** Render-thread stage history. The operator preview and unrelated screens sample their live images. */
public final class StagePresentationDelay {
    private static final StagePresentationDelay INSTANCE = new StagePresentationDelay();
    private static final int SLOTS = 18;
    private static final int MIN_DELAY_MS = 35;
    private final HistoryTexture[] frames = new HistoryTexture[SLOTS];
    private final long[] timestamps = new long[SLOTS];
    private int next, slots = SLOTS;
    private long framePeriod;
    private GpuTexture source;
    private Identifier sourceId;
    private Identifier displayedFrame;
    private static final long FRAME_PERIOD_NS = 1_000_000_000L / 60;
    private long nextCapture;
    private long lastCapture;
    private long lastError;

    public static StagePresentationDelay get() { return INSTANCE; }

    private static final class HistoryTexture extends AbstractTexture {
        final Identifier id;

        HistoryTexture(int index, GpuTexture source, AbstractTexture live) {
            id = Identifier.fromNamespaceAndPath("miningqwq", "stage/history_" + index);
            var device = RenderSystem.getDevice();
            texture = device.createTexture(id::toString, GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    source.getFormat(), source.getWidth(0), source.getHeight(0), 1, 1);
            try {
                textureView = device.createTextureView(texture);
                sampler = live.getSampler();
            } catch (RuntimeException failure) {
                close();
                throw failure;
            }
        }
    }

    public void captureFromStageBrowserIfNeeded() {
        var bridge = StageCefAudioBridge.get();
        var projection = com.example.stagelink.StageClient.screening();
        var film = projection == null ? null : projection.display();
        int delayMs = film != null ? projection.delayMs() : bridge.isStreamLive() ? bridge.getEstimatedPresentationDelayMs() : 0;
        var browser = film == null ? StageBrowserHub.peek() : film;
        int fps = film == null ? 60 : projection.fps();
        framePeriod = 1_000_000_000L / fps;
        slots = film == null ? SLOTS : 2 + (220 * fps + 999) / 1000;
        var renderer = browser == null ? null : browser.getRenderer();
        var texture = renderer == null ? null : renderer.getTexture();
        if (delayMs < MIN_DELAY_MS || texture == null || texture.isClosed() || !renderer.isTextureReady()) {
            if (source != null) release();
            return;
        }
        long now = System.nanoTime();
        try {
            if (source != texture) {
                release();
                source = texture;
                sourceId = renderer.getTextureIdentifier();
            }
            if (lastCapture == 0 || now - nextCapture >= 0) capture(texture, now);
            int index = frameAtOrBefore(timestamps, now - Math.min(220, delayMs) * 1_000_000L);
            displayedFrame = index >= 0 ? frames[index].id : null;
        } catch (RuntimeException failure) {
            displayedFrame = null;
            if (lastError == 0 || now - lastError > 5_000_000_000L) {
                lastError = now;
                MiningQwQMod.LOGGER.warn("[StagePresentationDelay] GPU history copy failed", failure);
            }
        }
    }

    private void capture(GpuTexture texture, long now) {
        if (lastCapture != 0L && now - lastCapture > 500_000_000L) java.util.Arrays.fill(timestamps, 0L);
        var manager = Minecraft.getInstance().getTextureManager();
        if (frames[next] == null) {
            var frame = new HistoryTexture(next, texture, manager.getTexture(sourceId));
            try {
                manager.register(frame.id, frame);
            } catch (RuntimeException failure) {
                frame.close();
                throw failure;
            }
            frames[next] = frame;
        }
        RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(texture, frames[next].getTexture(),
                0, 0, 0, 0, 0, texture.getWidth(0), texture.getHeight(0));
        timestamps[next] = now;
        next = (next + 1) % slots;
        // Preserve the 220 ms window at high refresh rates without dropping every other jittery 60 Hz frame.
        nextCapture = nextDeadline(lastCapture, nextCapture, now, framePeriod);
        lastCapture = now;
    }

    static long nextDeadline(long last, long deadline, long now) {
        return nextDeadline(last,deadline,now,FRAME_PERIOD_NS);
    }

    private static long nextDeadline(long last,long deadline,long now,long period) {
        if (last == 0 || now - last > 500_000_000L) return now + period;
        return now + Math.max(period - (now - deadline), period / 2);
    }

    public Identifier resolveWorldDisplayTexture(Identifier live) {
        // Every tile in this extraction observes the same frame, even if the display deadline rolls over mid-wall.
        return displayedFrame != null && live.equals(sourceId) ? displayedFrame : live;
    }

    static int frameAtOrBefore(long[] timestamps, long target) {
        int oldest = -1, best = -1;
        for (int i = 0; i < timestamps.length; i++) {
            long time = timestamps[i];
            if (time == 0) continue;
            if (oldest < 0 || time < timestamps[oldest]) oldest = i;
            if (time <= target && (best < 0 || time > timestamps[best])) best = i;
        }
        return best >= 0 ? best : oldest;
    }

    public void release() {
        var client = Minecraft.getInstance();
        if (!client.isSameThread()) {
            client.execute(this::release);
            return;
        }
        for (int i = 0; i < SLOTS; i++) {
            if (frames[i] != null) client.getTextureManager().release(frames[i].id);
            frames[i] = null;
            timestamps[i] = 0L;
        }
        source = null;
        sourceId = null;
        displayedFrame = null;
        next = 0;
        lastCapture = 0;
        nextCapture = 0;
    }
}
