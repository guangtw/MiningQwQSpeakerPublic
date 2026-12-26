package com.example.client;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertTrue;

public class LiveWebUrlSyncInvariantTest {
    private static final Path PREVIEW = Path.of(
            "src/main/java/com/example/screen/StagePreviewScreen.java");
    private static final Path CONSOLE_SCREEN = Path.of(
            "src/main/java/com/example/screen/MusicConsoleScreen.java");
    private static final Path WEB_SCREEN = Path.of(
            "src/main/java/com/example/block/WebScreenBlockEntity.java");

    @Test
    public void remotePreviewOnlyPublishesConfirmedNavigation() throws Exception {
        String preview = Files.readString(PREVIEW);
        String tick = methodBody(preview, "public void tick()");
        assertTrue(tick.contains("liveUrlSync.observe("));
        org.junit.Assert.assertFalse(tick.contains("onAdopt.accept("));
        assertTrue(methodBody(preview,"private void adoptCurrent()").contains("onAdopt.accept("));

        String console = Files.readString(CONSOLE_SCREEN);
        String openPreview = methodBody(console, "private void openStagePreview()");
        assertTrue(openPreview.contains("pushWeb()"));
        assertTrue(methodBody(console,"private void pushWeb()").contains("Action.PUSH_STAGE"));
    }

    @Test
    public void directWorldInteractionArmsOriginOnlyUrlReporting() throws Exception {
        String source = Files.readString(WEB_SCREEN);
        String interaction = methodBody(source, "public void clientHandleUseHit(Vec3d hitPos, InteractionKind kind)");
        String lifecycle = methodBody(source, "public RinkuBrowser getOrCreateBrowser()");
        String report = methodBody(source, "private void reportLiveNavigationIfNeeded(String liveUrl)");

        assertTrue(interaction.contains("liveUrlSync.arm("));
        assertTrue(lifecycle.contains("reportLiveNavigationIfNeeded(live)"));
        assertTrue(report.contains("SetWebScreenUrlPacket.send(pos, candidate)"));
    }

    @Test
    public void shareableStageUrlsMustRejectEphemeralVideoCdns() throws Exception {
        String sync = Files.readString(Path.of(
                "src/main/java/com/example/client/LiveWebUrlSync.java"));
        assertTrue(sync.contains("isEphemeralVideoCdnUrl"));
        String resolver = Files.readString(Path.of(
                "src/main/java/com/example/audio/StageAudioResolver.java"));
        assertTrue(resolver.contains("bilivideo") && resolver.contains("googlevideo"));
    }

    private static String methodBody(String source, String signature) {
        int signatureStart = source.indexOf(signature);
        assertTrue("missing method: " + signature, signatureStart >= 0);
        int bodyStart = source.indexOf('{', signatureStart + signature.length());
        assertTrue("missing method body: " + signature, bodyStart >= 0);
        int depth = 0;
        for (int i = bodyStart; i < source.length(); i++) {
            char ch = source.charAt(i);
            if (ch == '{') {
                depth++;
            } else if (ch == '}' && --depth == 0) {
                return source.substring(bodyStart + 1, i);
            }
        }
        throw new AssertionError("unterminated method body: " + signature);
    }
}
