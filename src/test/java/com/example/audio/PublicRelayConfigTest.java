package com.example.audio;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class PublicRelayConfigTest {
    @Test
    public void freshInstallDoesNotSelectAnyRelay() {
        assertEquals("", NeteaseAudioSourceConfig.DEFAULT_API_BASE);
    }

    @Test
    public void onlyExplicitHttpEndpointsCanBecomeTheRelay() {
        assertEquals("http://127.0.0.1:3600/api",
                NeteaseAudioSourceConfig.normalizeRelayBase(" http://127.0.0.1:3600/api/ "));
        assertEquals("https://relay.example.invalid", NeteaseAudioSourceConfig.normalizeRelayBase(
                "https://relay.example.invalid/"));
        assertEquals("", NeteaseAudioSourceConfig.normalizeRelayBase("file:///tmp"));
        assertEquals("", NeteaseAudioSourceConfig.normalizeRelayBase("https://user@relay.example.invalid"));
        assertEquals("", NeteaseAudioSourceConfig.normalizeRelayBase("https://relay.example.invalid/?q=1"));
    }
}
