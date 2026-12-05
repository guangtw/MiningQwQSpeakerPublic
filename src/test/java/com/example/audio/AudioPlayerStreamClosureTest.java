package com.example.audio;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.fail;

public class AudioPlayerStreamClosureTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void invalidAudioProbeReleasesFileForImmediateReplacement() throws Exception {
        File invalid = temporaryFolder.newFile("song_3399839173.mp3");
        Files.writeString(invalid.toPath(), "<!doctype html><title>404</title>");

        try {
            AudioPlayer.openPlayableAudioStream(invalid);
            fail("invalid HTML must not be accepted as playable audio");
        } catch (Exception expected) {
            // expected
        }

        File replacement = new File(temporaryFolder.getRoot(), "replacement.mp3");
        Files.move(invalid.toPath(), replacement.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.delete(replacement.toPath());
        assertFalse(replacement.exists());
    }
}
