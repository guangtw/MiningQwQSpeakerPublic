package com.example.client;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class LiveWebUrlSyncTest {
    @Test
    public void reportsOnlyAfterExplicitInteractionAndStableDebounce() {
        LiveWebUrlSync sync = new LiveWebUrlSync();

        assertEquals("", sync.observe("https://example.com/video/1", "https://example.com", 1_000L));

        sync.arm(1_000L);
        assertEquals("", sync.observe("https://example.com/video/1", "https://example.com", 1_000L));
        assertEquals("", sync.observe("https://example.com/video/1", "https://example.com", 1_349L));
        assertEquals("https://example.com/video/1",
                sync.observe("https://example.com/video/1", "https://example.com", 1_350L));
    }

    @Test
    public void deduplicatesAuthoritativeAndPreviouslyReportedUrls() {
        LiveWebUrlSync sync = new LiveWebUrlSync();
        sync.arm(2_000L);

        assertEquals("", sync.observe("https://example.com/", "https://example.com", 2_000L));
        assertEquals("", sync.observe("https://example.com/", "https://example.com", 2_500L));

        assertEquals("", sync.observe("https://example.com/watch/2", "https://example.com", 2_600L));
        assertEquals("https://example.com/watch/2",
                sync.observe("https://example.com/watch/2", "https://example.com", 2_950L));
        assertEquals("", sync.observe("https://example.com/watch/2", "https://example.com", 4_000L));
    }

    @Test
    public void rateLimitsRapidRedirectsWithoutDroppingFinalCandidate() {
        LiveWebUrlSync sync = new LiveWebUrlSync();
        sync.arm(3_000L);
        sync.observe("https://example.com/redirect-1", "https://example.com", 3_000L);
        assertEquals("https://example.com/redirect-1",
                sync.observe("https://example.com/redirect-1", "https://example.com", 3_350L));

        sync.observe("https://example.com/final", "https://example.com", 3_400L);
        assertEquals("", sync.observe("https://example.com/final", "https://example.com", 3_750L));
        assertEquals("https://example.com/final",
                sync.observe("https://example.com/final", "https://example.com", 4_100L));
    }

    @Test
    public void canonicalizesBilibiliWatchPagesForTogetherViewing() {
        assertEquals(
                "https://www.bilibili.com/video/BV1xx411c7mD",
                LiveWebUrlSync.canonicalWatchPageUrl(
                        "https://www.bilibili.com/video/BV1xx411c7mD?spm_id_from=333.1007"));
        assertEquals(
                "https://www.bilibili.com/bangumi/play/ep123456",
                LiveWebUrlSync.canonicalWatchPageUrl(
                        "https://www.bilibili.com/bangumi/play/ep123456?from_spmid=search"));
        assertEquals(
                "https://www.bilibili.com/bangumi/play/ss12345",
                LiveWebUrlSync.canonicalWatchPageUrl(
                        "https://www.bilibili.com/bangumi/play/ss12345"));
        assertEquals("", LiveWebUrlSync.canonicalWatchPageUrl(
                "https://xy.bilivideo.com/upgcxcode/foo.m4s?expires=1"));
        assertEquals(
                "https://search.bilibili.com/all?keyword=x",
                LiveWebUrlSync.canonicalWatchPageUrl("https://search.bilibili.com/all?keyword=x"));
    }

    @Test
    public void prefersCanonicalPageMarkerOverSearchBarUrl() {
        String probed = com.example.audio.StageAudioResolver.parsePageUrlFromTitle(
                "搜索 //__MQP__|https://www.bilibili.com/video/BV1xx411c7mD?spm=1");
        assertEquals("https://www.bilibili.com/video/BV1xx411c7mD?spm=1", probed);
        assertEquals(
                "https://www.bilibili.com/video/BV1xx411c7mD",
                LiveWebUrlSync.canonicalWatchPageUrl(probed));
    }

    @Test
    public void keepsBilibiliWatchPagesShareableWithoutForwardingPlayUrls() {
        assertEquals(
                "https://www.bilibili.com/bangumi/play/ss12345",
                LiveWebUrlSync.shareableUrl("https://www.bilibili.com/bangumi/play/ss12345"));
        assertEquals(
                "https://www.bilibili.com/video/BV1xx411c7mD",
                LiveWebUrlSync.shareableUrl("https://www.bilibili.com/video/BV1xx411c7mD"));
    }

    @Test
    public void rejectsBilibiliMemberPlayUrlsBlobsAndVideoCdns() {
        String[] rejected = {
                "blob:https://www.bilibili.com/4f2a-uuid",
                "https://xy.bilivideo.com/upgcxcode/foo.m4s?expires=1710000000&og=hw",
                "https://upos-sz-mirrorcos.bilivideo.com/upgcxcode/bar.m4s?deadline=1",
                "https://cn-hbxx.bilivideo.cn/live-bvc/playlist.m3u8?expires=1",
                "https://r1---sn-abc.googlevideo.com/videoplayback?expire=1"
        };
        for (String url : rejected) {
            LiveWebUrlSync sync = new LiveWebUrlSync();
            sync.arm(6_000L);
            assertEquals(url, "", LiveWebUrlSync.shareableUrl(url));
            assertEquals(url, "", sync.observe(url, "https://www.bilibili.com", 6_000L));
            assertEquals(url, "", sync.observe(url, "https://www.bilibili.com", 6_500L));
        }
    }

    @Test
    public void rejectsLocalDangerousAndCredentialBearingUrls() {
        LiveWebUrlSync sync = new LiveWebUrlSync();
        String[] rejected = {
                "about:blank",
                "data:text/html,hello",
                "file:///C:/secret.txt",
                "javascript:alert(1)",
                "https://user:password@example.com/watch",
                "not a url"
        };

        for (String url : rejected) {
            sync.arm(5_000L);
            assertEquals("", sync.observe(url, "https://example.com", 5_000L));
            assertEquals("", sync.observe(url, "https://example.com", 5_500L));
        }
    }

    @Test
    public void stopsReportingWhenInteractionWindowExpires() {
        LiveWebUrlSync sync = new LiveWebUrlSync();
        sync.arm(10_000L);

        assertEquals("", sync.observe("https://example.com/late", "https://example.com", 22_001L));
        assertEquals("", sync.observe("https://example.com/late", "https://example.com", 23_000L));
    }
}
