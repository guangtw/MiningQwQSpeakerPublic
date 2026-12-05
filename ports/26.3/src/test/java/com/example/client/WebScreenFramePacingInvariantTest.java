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

        try (var jar = new java.util.jar.JarFile(System.getProperty("miningqwq.packagedJar"))) {
            assertTrue("the distributed jar embeds Rinku", jar.stream().anyMatch(e -> e.getName().startsWith("META-INF/jars/rinku-")));
            assertFalse("the distributed jar does not embed the capped MCEF backend", jar.stream().anyMatch(e -> e.getName().startsWith("META-INF/jars/mcef-")));
        }
        de.keksuccino.rinku.RinkuBrowser.class.getMethod("setWindowlessFrameRate", int.class);
        assertTrue("the block entity accepts Rinku texture views on Vulkan", blockEntity.contains("isTextureReady()"));
        assertFalse("a Vulkan image has no OpenGL texture ID", blockEntity.contains("getTextureID()"));
        assertTrue("stage browser must explicitly request a 60fps OSR paint cadence",
                hub.contains("setWindowlessFrameRate(60)"));
        assertFalse("already-visible browser must not receive a periodic visibility nudge",
                hub.contains("nudgeVisible(false)"));
        assertTrue("browser lifecycle JNI and JS maintenance must stay off the per-frame hot path",
                blockEntity.contains("LIFECYCLE_MIN_INTERVAL_NS = 250_000_000L"));
        assertFalse("BER must not trigger a second full-resolution delay copy during the same frame",
                renderer.contains("captureFromStageBrowserIfNeeded"));
        String delay = Files.readString(Path.of("src/main/java/com/example/client/render/StagePresentationDelay.java"));
        assertTrue("only the active stage image uses delayed frames", delay.contains("live.equals(sourceId)"));
        assertTrue("history copies through the configured graphics backend", delay.contains("copyTextureToTexture("));
        assertFalse(delay.contains("org.lwjgl.opengl"));
        String mixins = Files.readString(Path.of("src/main/resources/miningqwq.mixins.json"));
        assertTrue("the Rinku source image must support transfer on Vulkan", mixins.contains("RinkuCopySourceMixin"));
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
                preview.contains("browser.getTextureIdentifier()")
                        && preview.contains("contentX0, contentY0, contentX1, contentY1, 0f, 1f, 0f, 1f")
                        && !preview.contains("resolveWorldDisplayTexture")
                        && !preview.contains("coverCroppedCellUv"));
    }
}
