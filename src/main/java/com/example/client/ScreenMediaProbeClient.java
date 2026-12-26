package com.example.client;

import com.example.util.LoadedWorldAccess;
import de.keksuccino.rinku.Rinku;
import de.keksuccino.rinku.RinkuClient;
import com.example.audio.StageAudioResolver;
import com.example.block.WebScreenBlockEntity;
import com.example.network.ScreenMediaDiscoveredPacket;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.handler.CefDisplayHandlerAdapter;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 客户端探针读取器：从 CEF {@code onTitleChange}/{@code onConsoleMessage} 读取
 * StageAudioResolver 写入的 {@code //__MQ__} / {@code //__MQV__} 标记。
 * 媒体 URL 变化时通过 ScreenMediaDiscoveredPacket 上行；视频矩形只用于本机巨幕 UV 裁切。
 */
@Environment(EnvType.CLIENT)
public final class ScreenMediaProbeClient {

    private static final long SCAN_INTERVAL_MS = 1500L;
    private static final Map<BlockPos, String> LAST_REPORTED = new HashMap<>();
    private static final AtomicBoolean HANDLER_REGISTERED = new AtomicBoolean();
    private static final AtomicReference<String> LAST_PROBE_TEXT = new AtomicReference<>("");

    private static volatile java.util.UUID nonce = java.util.UUID.randomUUID();

    public static String probe(BlockPos pos) {
        return StageAudioResolver.buildProbeScript(pos,nonce);
    }

    public static void clear() {
        LAST_PROBE_TEXT.set("");
        LAST_REPORTED.clear();
        nonce = java.util.UUID.randomUUID();
    }

    private static long nextScanAtMs = 0L;

    private ScreenMediaProbeClient() {
    }

    public static String lastProbeText() {
        String text = LAST_PROBE_TEXT.get();
        return text != null ? text : "";
    }

    public static void clientTick() {
        tryRegisterDisplayHandler();
        long now = System.currentTimeMillis();
        if (now < nextScanAtMs) {
            return;
        }
        nextScanAtMs = now + SCAN_INTERVAL_MS;
        applyLatestProbe(false);
    }

    static void tryRegisterDisplayHandler() {
        if (HANDLER_REGISTERED.get()) {
            return;
        }
        try {
            if (!Rinku.isInitialized()) {
                return;
            }
            RinkuClient client = Rinku.getClient();
            if (client == null) {
                return;
            }
            if (!HANDLER_REGISTERED.compareAndSet(false, true)) {
                return;
            }
            client.addDisplayHandler(new CefDisplayHandlerAdapter() {
                @Override
                public void onTitleChange(CefBrowser browser, String title) {
                    if (browser == StageBrowserHub.peek()) acceptProbeText(title);
                }

                @Override
                public void onAddressChange(CefBrowser browser, CefFrame frame, String url) {
                    if (browser != StageBrowserHub.peek() || (frame != null && !frame.isMain())) {
                        return;
                    }
                    LAST_PROBE_TEXT.set("");
                    MinecraftClient mc = MinecraftClient.getInstance();
                    if (mc != null) {
                        mc.execute(() -> applyLatestProbe(true));
                    }
                }

                @Override
                public boolean onConsoleMessage(CefBrowser browser, org.cef.CefSettings.LogSeverity level,
                        String message, String source, int line) {
                    if (browser == StageBrowserHub.peek() && message != null && (message.contains("//__MQ__|") || message.contains("//__MQV__|"))) {
                        acceptProbeText(message);
                        return true;
                    }
                    return false;
                }
            });
        } catch (Throwable ignored) {
            HANDLER_REGISTERED.set(false);
        }
    }

    private static void acceptProbeText(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        String token = nonce.toString();
        if (text.length() > 32768 || !text.contains("__|" + token + "|")) return;
        String clean = text.replace("__|" + token + "|", "__|");
        for (String marker : java.util.List.of("//__MQ__|", "//__MQV__|", "//__MQC__|", "//__MQP__|")) {
            if (text.replace(marker + token + "|", "").contains(marker)) return;
        }
        // The geometry-only console fallback often follows a complete title in the same frame.
        if (!clean.isEmpty() && LAST_PROBE_TEXT.get().contains(clean)) return;
        LAST_PROBE_TEXT.set(clean);
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc != null) {
            mc.execute(() -> applyLatestProbe(false));
        }
    }

    private static void applyLatestProbe(boolean resetCrop) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc == null || mc.world == null || mc.player == null) {
            LAST_REPORTED.clear();
            return;
        }

        String probed = LAST_PROBE_TEXT.get();
        if (probed == null) {
            probed = "";
        }

        BlockPos playerPos = mc.player.getBlockPos();
        int radius = 96;
        int chunkRange = (radius >> 4) + 1;
        int cx = playerPos.getX() >> 4;
        int cz = playerPos.getZ() >> 4;

        for (int dx = -chunkRange; dx <= chunkRange; dx++) {
            for (int dz = -chunkRange; dz <= chunkRange; dz++) {
                int chunkX = cx + dx;
                int chunkZ = cz + dz;
                if (!mc.world.isChunkLoaded(chunkX, chunkZ)) {
                    continue;
                }
                var chunk = LoadedWorldAccess.getChunk(mc.world, chunkX, chunkZ);
                if (chunk == null) {
                    continue;
                }
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (!(be instanceof WebScreenBlockEntity screen)) {
                        continue;
                    }
                    if (!screen.isClusterOrigin() || screen.getUrl().isEmpty()) {
                        continue;
                    }

                    if (resetCrop) {
                        screen.applyClientVideoCrop(StageAudioResolver.VideoCrop.fullFrame());
                    }
                    if (screen.getOrCreateBrowser() == null) {
                        continue;
                    }
                    if (!resetCrop && !probed.isEmpty()) {
                        screen.applyClientVideoCrop(StageAudioResolver.mergeDetectedVideoCrop(
                                screen.getClientVideoCrop(), probed));
                    }

                    if (probed.isEmpty()) {
                        continue;
                    }
                    String discovered = StageAudioResolver.parseDiscoveredFromTitle(probed);
                    if (discovered.isEmpty()) {
                        continue;
                    }

                    BlockPos originPos = screen.getPos();
                    String last = LAST_REPORTED.get(originPos);
                    if (discovered.equals(last)) {
                        continue;
                    }
                    LAST_REPORTED.put(originPos, discovered);
                    ScreenMediaDiscoveredPacket.send(originPos, discovered);
                }
            }
        }
        // The active preview owns clock reporting, including its one-second heartbeat.
    }
}
