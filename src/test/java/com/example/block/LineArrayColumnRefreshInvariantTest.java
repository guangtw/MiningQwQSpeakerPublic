package com.example.block;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LineArrayColumnRefreshInvariantTest {
    private static final Path SOURCE = Path.of(
            "src/main/java/com/example/block/LineArraySpeakerBlock.java");

    @Test
    public void placementTimeLayerRefreshUsesBlockStatesInsteadOfBlockEntities() throws IOException {
        String source = Files.readString(SOURCE);
        String refresh = methodBody(source,
                "public static void refreshColumnLayers(World world, BlockPos pos)");

        assertFalse("onBlockAdded runs before the new BlockEntity is enumerable",
                refresh.contains("SpeakerBlockEntity"));
        assertFalse("layer refresh must not depend on BlockEntity lookup timing",
                refresh.contains("LoadedWorldAccess.getBlockEntity"));
        assertTrue("layer refresh must walk the placed block states",
                refresh.contains("world.getBlockState"));
        assertTrue("layer changes must still invalidate the client chunk mesh",
                refresh.contains("Block.NOTIFY_LISTENERS"));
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
        throw new AssertionError("unterminated method: " + signature);
    }
}
