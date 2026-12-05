package com.example.block;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MusicConsoleAsyncWorldSafetyTest {
    private static final Path SOURCE = Path.of(
            "src/main/java/com/example/block/MusicConsoleBlockEntity.java");

    @Test
    public void deadBackgroundMutationEntryPointIsRemoved() throws IOException {
        String source = Files.readString(SOURCE);
        assertFalse("this zero-call method mutates BE and PersistentState on the Netease executor",
                source.contains("repairMissingSongPlayUrlAsync("));
    }

    @Test
    public void activeAsyncOperationsValidateWorldSessionBeforeMutation() throws IOException {
        String source = Files.readString(SOURCE);
        String play = methodBody(source, "public void playFromQueueAsync(int index, Runnable onComplete)");
        String playlist = methodBody(source,
                "public void importPlaylistFromNeteaseShare(String shareInput, PlayerEntity player)");

        assertTrue("play URL callbacks need a lifecycle generation token",
                play.contains("worldSessionGeneration.capture()"));
        assertTrue("play URL callbacks need a latest-request token",
                play.contains("playRequestGeneration.advance()"));
        assertTrue("play URL callback must revalidate the loaded BE before applying",
                play.contains("canApplyAsyncResult("));

        assertTrue("playlist callbacks need a lifecycle generation token",
                playlist.contains("worldSessionGeneration.capture()"));
        assertTrue("playlist callbacks need a latest-request token",
                playlist.contains("playlistImportGeneration.advance()"));
        assertTrue("playlist callback must revalidate the loaded BE before applying",
                playlist.contains("canApplyAsyncResult("));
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
