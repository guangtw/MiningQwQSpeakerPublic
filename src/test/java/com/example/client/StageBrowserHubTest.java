package com.example.client;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class StageBrowserHubTest {
    @Test
    public void allowsBlankButRejectsExternalInlinePages() {
        assertEquals("about:blank", StageBrowserHub.normalizeUrl(" about:blank "));
        assertEquals("",
                StageBrowserHub.normalizeUrl("data:text/html;charset=utf-8;base64,PGgxPk9LPC9oMT4="));
    }

    @Test
    public void normalizesStageMarkerAndBareWebHosts() {
        assertEquals("about:blank", StageBrowserHub.normalizeUrl("mqlyrics://v1"));
        assertEquals("https://www.bing.com", StageBrowserHub.normalizeUrl("www.bing.com"));
        assertEquals("https://www.bing.com", StageBrowserHub.normalizeUrl("https://www.bing.com"));
    }
}
