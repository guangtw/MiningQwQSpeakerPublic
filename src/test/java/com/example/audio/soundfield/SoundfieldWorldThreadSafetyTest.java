package com.example.audio.soundfield;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SoundfieldWorldThreadSafetyTest {
    @Test
    public void propagationWorldReadsAreScheduledOnMinecraftClientThread() throws IOException {
        String source = Files.readString(Path.of(
                "src/main/java/com/example/audio/soundfield/SoundfieldEngine.java"));
        String request = methodBody(source, "private void requestPropagation(boolean force)");
        String run = methodBody(source, "private void runPropagation()");

        assertFalse("ClientWorld is not safe on a generic executor",
                source.contains("Soundfield-Propagation"));
        assertFalse("world probing must not be owned by an ExecutorService",
                source.contains("ExecutorService propagationExecutor"));
        assertTrue("all world probing must enter through the client executor",
                request.contains("client.execute("));
        assertTrue("defense-in-depth must reject accidental off-thread calls",
                run.contains("!client.isOnThread()"));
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
