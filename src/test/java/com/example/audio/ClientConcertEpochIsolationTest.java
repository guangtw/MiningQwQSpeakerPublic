package com.example.audio;

import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertTrue;

public class ClientConcertEpochIsolationTest {
    private static final Path CLIENT = Path.of(
            "src/main/java/com/example/audio/ClientConcertAudioManager.java");

    @Test
    public void rebindingASpeakerToAnotherConsoleClearsStaleEpoch() throws Exception {
        String source = Files.readString(CLIENT);
        String play = methodBody(source, "public synchronized void playSpeaker(BlockPos consolePos, BlockPos speakerPos, String audioSource, String sourceUrl,");
        assertTrue("changing console owner must drop the previous epoch floor",
                play.contains("previousConsoleOwner") && play.contains("speakerSyncEpochs.remove(speakerPos)"));
        assertTrue(play.contains("speakerSourceArbiters.remove(speakerPos)"));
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
