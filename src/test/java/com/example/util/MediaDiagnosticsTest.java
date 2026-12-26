package com.example.util;

import com.example.audio.AudioPlayer;
import com.example.audio.NeteaseMusicAPI;
import com.google.gson.JsonObject;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.OutputStreamAppender;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletionException;

import static org.junit.Assert.*;

public class MediaDiagnosticsTest {
    private static final String MARKER = "mq-private-diagnostic-fixture";

    @Test public void noExceptionTextOrResponseFields() {
        var cause = new CompletionException(new IOException("https://stage.example/" + MARKER));
        assertEquals("CompletionException", MediaDiagnostics.failure(cause));
        assertEquals("连接超时", MediaDiagnostics.failure(new CompletionException(new SocketTimeoutException(MARKER))));
        var response = new JsonObject();
        response.addProperty("token", MARKER);
        response.addProperty("code", 403);
        assertEquals("code=403", MediaDiagnostics.response(response));
        response.addProperty("code", MARKER);
        assertFalse(MediaDiagnostics.response(response).contains(MARKER));
        response.addProperty("code", 123456789);
        assertFalse(MediaDiagnostics.response(response).contains("123456789"));
    }

    @Test public void badInputAndPlaybackErrorsDoNotReachTheLogOrStackTrace() {
        var buffer = new ByteArrayOutputStream();
        var layout = PatternLayout.newBuilder().withCharset(StandardCharsets.UTF_8)
                .withPattern("%logger %msg%n%throwable").build();
        var sink = OutputStreamAppender.newBuilder().setTarget(buffer).setLayout(layout)
                .setName("media-diagnostics-test").build();
        var logger = ((LoggerContext) LogManager.getContext(false)).getRootLogger();
        sink.start();
        logger.addAppender(sink);
        try {
            assertNull(NeteaseMusicAPI.validateAndFetchSong(MARKER));
            new AudioPlayer(MARKER, MARKER).play();
        } finally {
            logger.removeAppender(sink);
            sink.stop();
        }
        String log = buffer.toString(StandardCharsets.UTF_8);
        assertTrue(log.contains("[AudioPlayer]"));
        assertTrue(log.contains("[NeteaseMusicAPI]"));
        assertFalse(log.contains(MARKER));
    }
}
