package com.example.audio.soundfield;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PipelineClockTest {

    @Test
    public void advanceOnlyWhenRunning() {
        PipelineClock c = new PipelineClock();
        c.reset(48000f);
        c.advance(100);
        assertEquals(0L, c.getSampleIndex());
        c.start();
        c.advance(480);
        assertEquals(480L, c.getSampleIndex());
        c.setPaused(true);
        c.advance(480);
        assertEquals(480L, c.getSampleIndex());
        c.setPaused(false);
        c.advance(480);
        assertEquals(960L, c.getSampleIndex());
    }

    @Test
    public void seekMs() {
        PipelineClock c = new PipelineClock();
        c.reset(48000f);
        c.start();
        c.noteSeekMs(1000L);
        assertEquals(1000L, c.getAbsoluteMs());
        c.advance(4800);
        assertEquals(1100L, c.getAbsoluteMs());
    }

    @Test
    public void stop() {
        PipelineClock c = new PipelineClock();
        c.reset(44100f);
        c.start();
        assertTrue(c.isRunning());
        c.stop();
        assertFalse(c.isRunning());
    }
}
