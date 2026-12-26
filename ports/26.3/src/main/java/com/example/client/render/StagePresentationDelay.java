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
    private static final int SLOTS = PresentationHistory.SLOTS;
    private final HistoryTexture[] frames = new HistoryTexture[SLOTS];
    private final PresentationHistory history = new PresentationHistory();
    private int slots = SLOTS;
    private GpuTexture source;
    private Identifier sourceId;
    private Identifier displayedFrame;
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
        var film = projection == null ? null : projection.beginWorldFrame();
        int delayMs = film != null ? projection.historyDelayMs() : bridge.isStreamLive() ? bridge.getEstimatedPresentationDelayMs() : 0;
        var browser = film == null ? StageBrowserHub.peek() : film;
        int fps = film == null ? 60 : projection.fps();
        int capacity = film == null ? SLOTS : PresentationHistory.capacity(fps);
        var renderer = browser == null ? null : browser.getRenderer();
        var texture = renderer == null ? null : renderer.getTexture();
        if (delayMs < PresentationHistory.MIN_DELAY_MS || texture == null || texture.isClosed() || !renderer.isTextureReady()) {
            if (source != null) release();
            return;
        }
        long now = System.nanoTime();
        try {
            if (source != texture || slots != capacity) {
                release();
                slots = capacity;
                source = texture;
                sourceId = renderer.getTextureIdentifier();
            }
            if (history.due(now)) {
                capture(texture, history.slot());
                history.copied(now, slots, fps);
            }
            int index = history.select(now, delayMs);
            displayedFrame = index >= 0 ? frames[index].id : null;
        } catch (RuntimeException failure) {
            displayedFrame = null;
            if (lastError == 0 || now - lastError > 5_000_000_000L) {
                lastError = now;
                MiningQwQMod.LOGGER.warn("[StagePresentationDelay] GPU history copy failed", failure);
            }
        }
    }

    private void capture(GpuTexture texture, int next) {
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
    }

    public Identifier resolveWorldDisplayTexture(Identifier live) {
        // Every tile in this extraction observes the same frame, even if the display deadline rolls over mid-wall.
        return displayedFrame != null && live.equals(sourceId) ? displayedFrame : live;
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
        }
        source = null;
        sourceId = null;
        displayedFrame = null;
        history.clear();
    }
}
