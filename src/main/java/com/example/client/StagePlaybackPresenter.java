package com.example.client;

import com.example.audio.StageAudioResolver;
import com.example.audio.StageCefAudioBridge;
import com.example.network.StagePlaybackSyncPacket;
import de.keksuccino.rinku.RinkuBrowser;
import net.minecraft.client.MinecraftClient;

/**
 * 把服务端舞台播放时钟应用到本机共享浏览器：必要时导航，然后 seek/play。
 */
public final class StagePlaybackPresenter {
    private static volatile long lastAppliedAtMs;
    private static volatile String lastAppliedUrl = "";

    // Written and consumed on the Minecraft client thread. Keep only the newest report.
    private static StagePlaybackSyncPacket pendingNavigation;
    private static RinkuBrowser pendingBrowser;

    private StagePlaybackPresenter() {
    }

    public static void onServerSync(StagePlaybackSyncPacket packet) {
        if (packet == null) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            return;
        }
        if (StageBrowserHub.isInteractiveFocus()) {
            return;
        }
        String url = packet.url() != null ? packet.url() : "";
        if (url.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (url.equals(lastAppliedUrl)
                && now - lastAppliedAtMs < 400
                && !packet.playing()) {
            return;
        }
        lastAppliedUrl = url;
        lastAppliedAtMs = now;

        String live = StageBrowserHub.currentUrlOr("");
        boolean navigating = !StageBrowserHub.urlEquals(live, url);
        if (navigating) {
            StageBrowserHub.navigate(url);
        }
        StageCefAudioBridge.get().route(packet.consolePos(), false);
        StageCefAudioBridge.get().authorizeServerDirectedPlayback();
        RinkuBrowser browser = StageBrowserHub.peek();
        if (browser == null) {
            cancelNavigationClock();
            return;
        }
        if (navigating || browser.isLoading()) {
            pendingNavigation = packet;
            pendingBrowser = browser;
            if (navigating) return;
            // A subframe may still be loading after the main document received onLoadEnd.
        } else {
            cancelNavigationClock();
        }
        applyReport(packet);
    }

    static void onMainFrameLoaded(RinkuBrowser browser, String frameUrl) {
        StagePlaybackSyncPacket packet = pendingNavigation;
        if (packet == null || browser != pendingBrowser || browser != StageBrowserHub.peek()
                || !StageBrowserHub.urlEquals(frameUrl, packet.url())) {
            return;
        }
        cancelNavigationClock();
        if (MinecraftClient.getInstance().world != null && !StageBrowserHub.isInteractiveFocus()
                && StageBrowserHub.urlEquals(browser.getURL(), frameUrl)) {
            if (packet.playing()) StageCefAudioBridge.get().authorizeServerDirectedPlayback();
            applyReport(packet);
        }
    }

    static void cancelNavigationClock() {
        pendingNavigation = null;
        pendingBrowser = null;
    }

    private static void applyReport(StagePlaybackSyncPacket packet) {
        double target = StagePlaybackClock.targetPositionSec(packet.positionSec(), packet.reportedAtMs(),
                System.currentTimeMillis(), packet.playing());
        applyClock(target, packet.playing());
    }

    static void applyClock(double positionSec, boolean playing) {
        RinkuBrowser browser = StageBrowserHub.peek();
        if (browser == null) {
            return;
        }
        try {
            browser.executeJavaScript(
                    StageAudioResolver.buildPlaybackAlignScript(positionSec, playing),
                    browser.getURL() != null ? browser.getURL() : "",
                    0);
        } catch (Throwable ignored) {
        }
    }
}
