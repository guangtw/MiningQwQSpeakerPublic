package com.example.audio;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class StageAudioResolverCdnGuardTest {

    @Test
    public void memberPlayUrlsAreNotTreatableAsSharedMedia() {
        assertTrue(StageAudioResolver.isEphemeralVideoCdnUrl(
                "https://xy.bilivideo.com/upgcxcode/foo.m4s?expires=1710000000"));
        assertTrue(StageAudioResolver.isEphemeralVideoCdnUrl("blob:https://www.bilibili.com/uuid"));
        assertFalse(StageAudioResolver.looksLikeMediaUrl(
                "https://xy.bilivideo.com/upgcxcode/foo.m3u8?expires=1"));
        assertNull(StageAudioResolver.tryResolveDirect(
                "https://upos-sz-mirrorcos.bilivideo.com/foo.m3u8"));
        assertFalse(StageAudioResolver.isEphemeralVideoCdnUrl(
                "https://www.bilibili.com/bangumi/play/ss12345"));
        assertFalse(StageAudioResolver.isEphemeralVideoCdnUrl(
                "https://www.bilibili.com/video/BV1xx411c7mD"));
    }

    @Test
    public void probeScriptSkipsBlobAndBilibiliVideoCdnHosts() throws Exception {
        String script = Files.readString(Path.of(
                "src/main/java/com/example/audio/StageAudioResolver.java"), StandardCharsets.UTF_8);
        assertTrue(script.contains("u.indexOf('blob:')===0||u.indexOf('data:')===0"));
        assertTrue(script.contains("bilivideo"));
    }
}
