package com.example.audio.soundfield.dsp;

import org.junit.Test;
import static org.junit.Assert.*;

public class SpeakerAlignmentLineTest {
    @Test public void anEditChangesOnlyTheTwoFixedTapsAndIntroducesNoMovingReadHead() {
        FractionalDelay line = new FractionalDelay(4096);
        SpeakerAlignment alignment = new SpeakerAlignment(48000, line);
        alignment.target(3);
        for (int i = 0; i < 2000; i++) alignment.process(value(i));
        alignment.target(37);
        for (int i = 2000; i < 3200; i++) {
            float t = (i - 1999) / 1200f;
            float a = value(i - 144), b = value(i - 1776);
            float sample = alignment.process(value(i));
            assertEquals(a + (b - a) * t * t * (3 - 2 * t), sample, 2e-6f);
            assertTrue(Math.abs(sample) <= 1.000001f);
        }
        for (int i = 3200; i < 12000; i++) assertEquals(value(i - 1776), alignment.process(value(i)), 0f);
    }

    @Test public void continuousEditsCoalesceAndClearingDuringAFadeForgetsBothTaps() {
        FractionalDelay line = new FractionalDelay(4096);
        SpeakerAlignment alignment = new SpeakerAlignment(48000, line);
        alignment.target(0);
        for (int i = 0; i < 4096; i++) alignment.process(0.5f);
        for (int i = 0; i < 2400; i++) {
            if (i < 1200) alignment.target(i == 0 ? 8 : 10 + i % 20);
            assertEquals("correlated taps must not add gain", 0.5f, alignment.process(0.5f), 0);
            if (i == 1199) assertEquals(8 * 48, line.getDelaySamples(), 0);
        }
        assertEquals(29 * 48, line.getDelaySamples(), 0);
        alignment.target(5);
        alignment.process(0.5f);
        alignment.clear();
        alignment.target(10);
        for (int i = 0; i < 480; i++) assertEquals(0, alignment.process(1), 0);
        assertEquals(1, alignment.process(1), 0);
    }

    @Test public void fractionalSamplesStayAlignedAtDifferentRates() {
        for (int sr : new int[]{32000, 44100, 48000, 96000}) {
            var line = new FractionalDelay(65536);
            var calibration = new SpeakerAlignment(sr, line);
            calibration.target(37);
            assertEquals(sr * 0.037, line.getDelaySamples(), 0.0002);
            int peak = -1;
            float max = 0;
            for (int i = 0; i < sr / 20; i++) {
                float sample = calibration.process(i == 0 ? 1 : 0);
                if (sample > max) { peak = i; max = sample; }
            }
            assertEquals(Math.round(sr * 0.037), peak);
        }
    }

    private static float value(int i) {
        return (float) Math.sin(i * (i * 0.003 + 0.2));
    }
}
