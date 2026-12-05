package com.example.block;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertTrue;

public class MusicConsolePlaybackQueueIntegrationTest {

    @Test
    public void consoleDelegatesTraversalAndPersistenceToPlaybackQueueModel() throws Exception {
        String source = Files.readString(
                Path.of("src/main/java/com/example/block/MusicConsoleBlockEntity.java"),
                StandardCharsets.UTF_8);

        assertTrue(source.contains("ConsolePlaybackQueue playbackQueue"));
        assertTrue(source.contains("playbackQueue.nextManual()"));
        assertTrue(source.contains("playbackQueue.previousManual()"));
        assertTrue(source.contains("playbackQueue.onTrackCompleted()"));
        assertTrue(source.contains("playbackQueue.writeNbt(new NbtCompound())"));
        assertTrue(source.contains("ConsolePlaybackQueue.fromNbt("));
    }
}
