package com.example.block;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MusicConsoleChunkLoadSafetyTest {

    private static final Path SOURCE = Path.of(
            "src/main/java/com/example/block/MusicConsoleBlockEntity.java");

    @Test
    public void setWorld_defersPersistentLibraryRestoreUntilServerTick() throws IOException {
        String source = Files.readString(SOURCE);

        String setWorld = methodBody(source, "public void setWorld(World world)");
        String serverTick = methodBody(source, "public void serverTick()");

        assertFalse(
                "setWorld runs while its chunk future is incomplete; restoring there can self-deadlock in markDirty",
                setWorld.contains("ensureSongLibraryRestored()"));
        assertTrue(
                "the deferred restore must still run after the block entity reaches its normal server tick",
                serverTick.contains("ensureSongLibraryRestored()"));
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
