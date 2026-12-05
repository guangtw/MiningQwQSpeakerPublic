package com.example.client;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class StageBrowserHubTest {
    @Test
    public void preservesCefLocalSchemesWithoutAddingHttps() {
        assertEquals("about:blank", StageBrowserHub.normalizeUrl(" about:blank "));
        assertEquals("data:text/html;charset=utf-8;base64,PGgxPk9LPC9oMT4=",
                StageBrowserHub.normalizeUrl("data:text/html;charset=utf-8;base64,PGgxPk9LPC9oMT4="));
    }

    @Test
    public void normalizesStageMarkerAndBareWebHosts() {
        assertEquals("about:blank", StageBrowserHub.normalizeUrl("mqlyrics://v1"));
        assertEquals("https://www.bing.com", StageBrowserHub.normalizeUrl("www.bing.com"));
        assertEquals("https://www.bing.com", StageBrowserHub.normalizeUrl("https://www.bing.com"));
    }
}
