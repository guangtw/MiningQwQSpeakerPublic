package com.example.util;

import com.example.audio.SharedPlayUrlCache;
import org.junit.Test;
import java.net.URI;
import java.io.*;
import static org.junit.Assert.*;

public class SafeUrlPolicyTest {
    @Test public void proxyAndLanExceptionsAreLocalAndNarrow() throws Exception {
        var off = new SafeUrlPolicy.Network(false,false,java.util.Set.of());
        var proxy = new SafeUrlPolicy.Network(true,false,java.util.Set.of());
        var lan = new SafeUrlPolicy.Network(false,true,java.util.Set.of("media.example"));
        for (String ip : new String[]{"198.18.0.5","198.19.255.254"}) {
            var addr=java.net.InetAddress.getByName(ip);
            assertFalse(off.permits("media.example",addr));
            assertTrue(proxy.permits("media.example",addr));
            assertFalse(proxy.permits(ip,addr));
            assertFalse(lan.permits("media.example",addr));
        }
        for (String ip : new String[]{"192.168.1.8","100.64.1.2","10.2.2.2"}) {
            var addr=java.net.InetAddress.getByName(ip);
            assertFalse(proxy.permits("media.example",addr));
            assertTrue(lan.permits("media.example",addr));
            assertFalse(lan.permits("media.example.attacker",addr));
        }
        for (String ip : new String[]{"127.0.0.1","169.254.169.254","::1","0.0.0.0"})
            assertFalse(lan.permits("media.example",java.net.InetAddress.getByName(ip)));
    }

    @Test public void onlyExternalAddressesAndExplicitLyricsMarkersAreAccepted() {
        for (String raw : new String[]{"file:///tmp/song", "javascript:alert(1)", "data:text/plain,x",
                "https://example.org@127.0.0.1", "http://localhost", "http://127.1", "http://0177.0.0.1",
                "https://[::1]", "http://[fc00::1]", "http://[::ffff:192.168.0.1]", "http://169.254.169.254",
                "http://100.64.1.1", "http://224.0.0.1", "https://example.org\\@a.org", "http://0x7f000001"}) {
            assertNull(raw, SafeUrlPolicy.external(raw));
        }
        assertEquals("", SafeUrlPolicy.screen("mqlyrics://v1", 2048, false));
        assertEquals("mqlyrics://v1", SafeUrlPolicy.screen("mqlyrics://v1", 2048, true));
        assertEquals("", SafeUrlPolicy.screen("mqlyrics://v1?x=1", 2048, true));
    }

    @Test public void credentialsAndSharedMediaHaveSeparateDestinations() throws Exception {
        assertTrue(SafeUrlPolicy.accountHost(URI.create("https://music.163.com/a").toURL()));
        for (String raw : new String[]{"http://music.163.com/a", "https://music.163.com.invalid/",
                "https://music.163.com:1234/", "https://m7.music.126.net/a", "https://163cn.tv/a"}) {
            assertFalse(SafeUrlPolicy.accountHost(URI.create(raw).toURL()));
        }
        assertTrue(SharedPlayUrlCache.isTrustedShareUrl("https://m7.music.126.net/a"));
        assertFalse(SharedPlayUrlCache.isTrustedShareUrl("https://a.nosdn.126.net/a"));
        assertFalse(SharedPlayUrlCache.isTrustedShareUrl("http://m7.music.126.net/a"));
        assertFalse(SafeUrlPolicy.musicLink("https://music.163.com.invalid/a"));
    }

    @Test public void bodyIsRejectedAsSoonAsItExceedsTheLimit() throws Exception {
        var bytes = new ByteArrayInputStream(new byte[100]);
        assertThrows(IOException.class, () -> SafeUrlPolicy.read(bytes, 12));
        assertEquals(87, bytes.available());
    }
}
