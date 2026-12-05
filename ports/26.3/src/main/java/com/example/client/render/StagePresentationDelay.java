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
    private int next;
    private GpuTexture source;
    private Identifier sourceId;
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
        if (!bridge.isStreamLive() || bridge.getEstimatedPresentationDelayMs() < MIN_DELAY_MS) {
            if (source != null) release();
            return;
        }
        var browser = StageBrowserHub.peek();
        if (browser == null || browser.getRenderer() == null) return;
        var renderer = browser.getRenderer();
        var texture = renderer.getTexture();
        if (!renderer.isTextureReady() || texture == null || texture.isClosed()) return;
        long now = System.nanoTime();
        if (now < nextCapture) return;
        if (lastCapture != 0L && now - lastCapture > 500_000_000L) java.util.Arrays.fill(timestamps, 0L);
        try {
            if (source != texture) {
                release();
                source = texture;
                sourceId = renderer.getTextureIdentifier();
            }
            var manager = Minecraft.getInstance().getTextureManager();
            if (frames[next] == null) {
                var frame = new HistoryTexture(next, source, manager.getTexture(sourceId));
                manager.register(frame.id, frame);
                frames[next] = frame;
            }
            RenderSystem.getDevice().createCommandEncoder().copyTextureToTexture(source, frames[next].getTexture(),
                    0, 0, 0, 0, 0, source.getWidth(0), source.getHeight(0));
            timestamps[next] = now;
            next = (next + 1) % SLOTS;
            // The history must cover 220 ms even on high-refresh-rate displays.
            nextCapture = Math.max(nextCapture + FRAME_PERIOD_NS, now + FRAME_PERIOD_NS / 2);
            lastCapture = now;
        } catch (RuntimeException failure) {
            if (now - lastError > 5_000_000_000L) {
                lastError = now;
                MiningQwQMod.LOGGER.warn("[StagePresentationDelay] GPU history copy failed", failure);
            }
        }
    }

    public Identifier resolveWorldDisplayTexture(Identifier live) {
        var bridge = StageCefAudioBridge.get();
        int delay = bridge.getEstimatedPresentationDelayMs();
        if (!live.equals(sourceId) || !bridge.isStreamLive() || delay < MIN_DELAY_MS) return live;
        long target = System.nanoTime() - Math.min(220, delay) * 1_000_000L;
        int oldest = -1, best = -1;
        for (int i = 0; i < SLOTS; i++) {
            long time = timestamps[i];
            if (time == 0) continue;
            if (oldest < 0 || time < timestamps[oldest]) oldest = i;
            if (time <= target && (best < 0 || time > timestamps[best])) best = i;
        }
        int index = best >= 0 ? best : oldest;
        return index >= 0 ? frames[index].id : live;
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
        next = 0;
        lastCapture = 0;
        nextCapture = 0;
    }
}
