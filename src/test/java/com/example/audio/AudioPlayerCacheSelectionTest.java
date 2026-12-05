package com.example.audio;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class AudioPlayerCacheSelectionTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void findsPlayableSongCacheAcrossUrlExtensions() throws Exception {
        File corruptMp3 = temporaryFolder.newFile("song_209314.mp3");
        File playableFlac = temporaryFolder.newFile("song_209314.flac");
        Files.writeString(corruptMp3.toPath(), "not audio");
        Files.writeString(playableFlac.toPath(), "valid audio");

        File selected = AudioPlayer.findExistingPlayableSongCache(
                temporaryFolder.getRoot(), "209314", file -> file.equals(playableFlac));

        assertEquals(playableFlac, selected);
    }

    @Test
    public void doesNotConfuseSongIdsOrPartialDownloads() throws Exception {
        temporaryFolder.newFile("song_2093140.flac");
        temporaryFolder.newFile("song_209314.mp3.part");

        File selected = AudioPlayer.findExistingPlayableSongCache(
                temporaryFolder.getRoot(), "209314", file -> true);

        assertNull(selected);
    }
}
