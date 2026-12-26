package com.example.util;

import com.example.audio.StageAudioResolver;
import com.example.client.LiveWebUrlSync;
import com.example.data.CatalogFields;
import com.example.data.WorldPlaylist;
import com.example.data.WorldSong;
import org.junit.Test;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.*;

public class MediaReferencesTest {
    private static final String LINK="https://stage.example/take.wav";

    @Test public void sessionStampOnlyChangesTheFourMarkerPrefixes() throws java.io.IOException {
        var session=java.util.UUID.fromString("92290cf7-646d-4810-8abf-40242dcd7f60");
        String probe=StageAudioResolver.buildProbeScript(null,session);
        for (String marker:List.of("//__MQ__|","//__MQV__|","//__MQC__|","//__MQP__|"))
            assertTrue(probe.contains(marker + session + "|"));
        assertTrue(probe.contains("__mqVideoMarker__||"));
        assertFalse(probe.contains("__mqVideoMarker__|" + session));
        String export=System.getenv("MQ_WEB_PROBE");
        if (export!=null) java.nio.file.Files.writeString(java.nio.file.Path.of(export),probe);
    }

    @Test public void temporaryGrantsNeverReachScreensCatalogOrAutoDetectedSources() {
        for (String tail:List.of("?code=sample","#access_token=sample","?id=1&%61pi%5fkey=sample",
                "?X-Amz-Signature=sample","?X-Goog-Credential=sample","?AWSAccessKeyId=sample",
                "?X-OSS-Expires=42","?expiry=7&Key-Pair-Id=sample","?auth_key=sample","?Policy=sample",
                "?st=10&se=20&sig=sample","?SESSION_ID=sample","?key=sample","?txSecret=sample",
                "?a=1;JSESSIONID=sample","?next=https%3A%2F%2Fsite.example%2Fa%3Ftoken%3Dsample",
                "#/play?passWord=sample","?next=%25253Fsecret%25253Dsample","?n=%00",
                "/token/sample","?goto=http://user:sample@media.example/","?request=%3Fcookie=sample")) {
            String raw=LINK+tail;
            assertNotNull(tail, SafeUrlPolicy.external(raw)); // Still available to authorized network workers.
            assertFalse(tail, MediaReferences.shareable(raw));
            assertEquals(tail, "", SafeUrlPolicy.screen(raw,4096,false));
            assertEquals(tail, "", LiveWebUrlSync.shareableUrl(raw));
            assertEquals(tail, "", CatalogFields.playback(raw));
            assertNull(tail, StageAudioResolver.tryResolveDirect(raw));
            assertEquals(tail, "", StageAudioResolver.parseDiscoveredFromTitle("show //__MQ__|0:1:2|"+raw));
            assertEquals(tail, "", StageAudioResolver.parsePageUrlFromTitle("show //__MQP__|"+raw));
            var song=new WorldSong("42","Intro","","",raw,32000,raw);
            assertEquals("42",song.id());
            assertEquals("",song.playUrl());
            assertEquals("",song.albumPic());
            assertEquals("",new WorldPlaylist("a","Live","web",List.of("42"),raw).coverUrl());
        }
    }

    @Test public void decodingIsBoundedAndRefusesFurtherEscapes() {
        String suffix="?to=%3Fjwt%3Dsample";
        for (int i=0;i<12;i++) {
            assertFalse(MediaReferences.shareable(LINK+suffix));
            suffix=URLEncoder.encode(suffix,StandardCharsets.UTF_8);
        }
        assertFalse(MediaReferences.shareable(LINK+"?password%5B%5D=sample"));
        assertFalse(MediaReferences.shareable(LINK+"?s="+"%25".repeat(1500)));
    }

    @Test public void publicDomainAndAssetReferencesRoundTripWithoutReencoding() {
        for (String raw:List.of(LINK,LINK+"?track=01","https://media.example/a%20b.ogg",
                "https://www.youtube.com/watch?v=a_B-c&t=40","https://www.bilibili.com/video/BV1ok?spm_id_from=333.99",
                "https://music.163.com/song/media/outer/url?id=123.mp3",
                "https://music.163.com/#/playlist?id=123","https://p2.music.126.net/aBc/42.jpg?param=80y80")) {
            assertTrue(raw,MediaReferences.shareable(raw));
            assertEquals(raw,CatalogFields.url(raw,4096));
            assertEquals(raw,SafeUrlPolicy.screen(raw,4096,false));
        }
        String asset="asset://"+"ab".repeat(32)+".flac";
        assertEquals(asset,CatalogFields.playback(asset));
        assertEquals("",SafeUrlPolicy.screen(asset,4096,false));
        assertEquals("123",CatalogFields.playback("123"));
        assertEquals("mqlyrics://v1?id=123",SafeUrlPolicy.screen("mqlyrics://v1?id=123",4096,true));
    }

    @Test public void onlyPublicLinksAreEligibleAndAutomaticUpdatesAreMoreRestrictive() {
        for (String raw:List.of("http://a/track.wav","http://localhost/song","http://192.168.2.56/x",
                "http://[::1]/playlist","file:///home/test/song.mp3","/home/test/song.mp3",
                "https://a.music.126.net/signed/song.mp3","https://m801.music.126.net/abc.mp3",
                "https://m3.jdymusic.example/x.mp3","https://media.example/path/file.m4s")) {
            assertFalse(raw,MediaReferences.shareable(raw));
            assertEquals(raw,"",CatalogFields.playback(raw));
        }
        String manual=LINK+"?custom=local";
        assertTrue(MediaReferences.shareable(manual));
        assertFalse(MediaReferences.automatic(manual));
        var sync=new LiveWebUrlSync();
        sync.arm(1);
        assertEquals("",sync.observe(manual,"",1000));
        assertEquals("",sync.observe(manual,"",1500));
        assertEquals("",sync.observe(LINK,"",2000));
        assertEquals(LINK,sync.observe(LINK,"",2500));
        String notBilibili="https://notbilibili.com/video/BV123";
        assertEquals(notBilibili,LiveWebUrlSync.canonicalWatchPageUrl(notBilibili));
    }
}
