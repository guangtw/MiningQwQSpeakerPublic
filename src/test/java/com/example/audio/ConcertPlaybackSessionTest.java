package com.example.audio;

import net.minecraft.util.math.BlockPos;
import org.junit.Test;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class ConcertPlaybackSessionTest {

    @Test
    public void preparationRetryPolicyIsBounded() {
        assertEquals(500L, ConcertPlaybackSession.preparationRetryDelayMs(1, true));
        assertEquals(2_000L, ConcertPlaybackSession.preparationRetryDelayMs(2, true));
        assertEquals(-1L, ConcertPlaybackSession.preparationRetryDelayMs(3, true));
        assertEquals(-1L, ConcertPlaybackSession.preparationRetryDelayMs(1, false));
    }

    @Test
    public void permanentPreparationFailuresAreNotRetried() {
        assertFalse(ConcertPlaybackSession.isRecoverablePreparationFailure(
                new SecurityException("文件验证失败")));
        assertFalse(ConcertPlaybackSession.isRecoverablePreparationFailure(
                new UnsupportedAudioFileException("unsupported")));
        assertFalse(ConcertPlaybackSession.isRecoverablePreparationFailure(
                new IOException("HTTP 403 FORBIDDEN")));
        assertTrue(ConcertPlaybackSession.isRecoverablePreparationFailure(
                new IOException("connect timed out")));
        assertTrue(ConcertPlaybackSession.isRecoverablePreparationFailure(
                new IOException("HTTP 503")));
    }

    @Test
    public void monoPcmIsDuplicatedToBothOutputChannels() {
        byte[] stereo = ConcertPlaybackSession.monoToStereoPcm16(
                new byte[] {0x34, 0x12, (byte) 0xFE, (byte) 0xFF}, 2);
        assertEquals(8, stereo.length);
        assertEquals(stereo[0], stereo[2]);
        assertEquals(stereo[1], stereo[3]);
        assertEquals(stereo[4], stereo[6]);
        assertEquals(stereo[5], stereo[7]);
        assertEquals((byte) 0xFE, stereo[4]);
    }

    @Test
    public void stopOffloadsStreamClose() throws Exception {
        CountDownLatch closeEntered = new CountDownLatch(1);
        CountDownLatch releaseClose = new CountDownLatch(1);
        CountDownLatch closeCompleted = new CountDownLatch(1);
        AudioInputStream stream = blockingCloseStream(closeEntered, releaseClose, closeCompleted);
        ConcertPlaybackSession session = new ConcertPlaybackSession(
                BlockPos.ORIGIN,
                1L,
                "netease",
                "https://example.invalid/audio",
                System.currentTimeMillis(),
                1,
                null);
        setMasterStream(session, stream);

        ExecutorService caller = Executors.newSingleThreadExecutor();
        Future<?> stopCall = caller.submit(session::stop);
        try {
            stopCall.get(500L, TimeUnit.MILLISECONDS);
            assertTrue("background stream close did not start",
                    closeEntered.await(1L, TimeUnit.SECONDS));
        } finally {
            releaseClose.countDown();
            caller.shutdownNow();
        }

        assertTrue("background stream close did not finish",
                closeCompleted.await(1L, TimeUnit.SECONDS));
    }

    private static AudioInputStream blockingCloseStream(
            CountDownLatch closeEntered,
            CountDownLatch releaseClose,
            CountDownLatch closeCompleted) {
        InputStream source = new InputStream() {
            @Override
            public int read() {
                return -1;
            }

            @Override
            public void close() throws IOException {
                closeEntered.countDown();
                try {
                    releaseClose.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted while closing", e);
                } finally {
                    closeCompleted.countDown();
                }
            }
        };
        AudioFormat format = new AudioFormat(44_100.0f, 16, 2, true, false);
        return new AudioInputStream(source, format, AudioSystem.NOT_SPECIFIED);
    }

    private static void setMasterStream(
            ConcertPlaybackSession session,
            AudioInputStream stream) throws ReflectiveOperationException {
        Field field = ConcertPlaybackSession.class.getDeclaredField("masterStream");
        field.setAccessible(true);
        field.set(session, stream);
    }

}
