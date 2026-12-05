package com.example.util;

import org.junit.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.Assert.assertFalse;

public class LoadedWorldAccessInvariantTest {
    private static final Pattern DIRECT_BLOCK_ENTITY_LOOKUP = Pattern.compile(
            "(?:world|serverWorld|client\\.world|mc\\.world|context\\.client\\(\\)\\.world)\\.getBlockEntity\\(");
    private static final Pattern LOADING_CHUNK_LOOKUP = Pattern.compile(
            "(?:world|serverWorld|client\\.world|mc\\.world)\\.getChunk\\([^,\\n]+,[^,\\n]+\\)");

    @Test
    public void modWorldQueriesUseTheCentralNoLoadBoundary() throws IOException {
        Path root = Path.of("src/main/java/com/example");
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                if (file.endsWith(Path.of("com/example/util/LoadedWorldAccess.java"))) {
                    continue;
                }
                String source = Files.readString(file);
                assertFalse(file + " directly calls World.getBlockEntity, which requests a FULL chunk",
                        DIRECT_BLOCK_ENTITY_LOOKUP.matcher(source).find());
                assertFalse(file + " calls the loading two-argument World.getChunk overload",
                        LOADING_CHUNK_LOOKUP.matcher(source).find());
            }
        }
    }
}
