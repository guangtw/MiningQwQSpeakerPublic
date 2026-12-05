package com.example.client;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class WebScreenFramePacingInvariantTest {

    @Test
    public void browserBackendTargetsSixtyFpsWithoutPerFrameLifecycleChurn() throws Exception {
        String build = Files.readString(Path.of("build.gradle"), StandardCharsets.UTF_8);
        String hub = Files.readString(Path.of(
                "src/main/java/com/example/client/StageBrowserHub.java"), StandardCharsets.UTF_8);
        String blockEntity = Files.readString(Path.of(
                "src/main/java/com/example/block/WebScreenBlockEntity.java"), StandardCharsets.UTF_8);
        String renderer = Files.readString(Path.of(
                "src/main/java/com/example/client/render/WebScreenBlockEntityRenderer.java"), StandardCharsets.UTF_8);
        String resolver = Files.readString(Path.of(
                "src/main/java/com/example/audio/StageAudioResolver.java"), StandardCharsets.UTF_8);
        String probe = Files.readString(Path.of(
                "src/main/java/com/example/client/ScreenMediaProbeClient.java"), StandardCharsets.UTF_8);
        String preview = Files.readString(Path.of(
                "src/main/java/com/example/screen/StagePreviewScreen.java"), StandardCharsets.UTF_8);

        assertTrue("browser backend must expose an uncapped JCEF frame-rate API",
                build.contains("de.keksuccino:rinku-fabric"));
        assertFalse("legacy MCEF 2.1.6 hard-caps OSR paint at 30fps",
                build.contains("com.cinemamod:mcef:2.1.6"));
        assertTrue("stage browser must explicitly request a 60fps OSR paint cadence",
                hub.contains("setWindowlessFrameRate(60)"));
        assertFalse("already-visible browser must not receive a periodic visibility nudge",
                hub.contains("nudgeVisible(false)"));
        assertTrue("browser lifecycle JNI and JS maintenance must stay off the per-frame hot path",
                blockEntity.contains("LIFECYCLE_MIN_INTERVAL_NS = 250_000_000L"));
        assertFalse("BER must not trigger a second full-resolution delay copy during the same frame",
                renderer.contains("captureFromStageBrowserIfNeeded"));
        assertTrue("page probe must locate the visible video element instead of replacing the control page",
                resolver.contains("querySelectorAll('video')")
                        && resolver.contains("getBoundingClientRect()")
                        && resolver.contains("//__MQV__|"));
        assertTrue("Bilibili-style players often nest the video in a same-origin iframe",
                resolver.contains("contentDocument"));
        assertTrue("probe markers must also go through console.info because pages overwrite document.title",
                resolver.contains("console.info"));
        assertTrue("world screen must crop its UVs to the detected video rectangle",
                renderer.contains("coverCroppedCellUv"));
        assertTrue("Rinku exposes titles only via CefDisplayHandler, not Browser.getTitle()",
                probe.contains("addDisplayHandler")
                        && probe.contains("onTitleChange")
                        && probe.contains("onConsoleMessage"));
        assertFalse("RinkuBrowser has no getTitle(); crop must not depend on a missing Java getter",
                probe.contains("getMethod(\"getTitle\")"));
        assertTrue("remote console must keep drawing the full browser page",
                preview.contains(".texture(0, 1)")
                        && preview.contains(".texture(1, 0)")
                        && !preview.contains("coverCroppedCellUv"));
    }
}
