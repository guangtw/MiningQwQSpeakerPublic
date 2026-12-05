package com.example.audio.soundfield;

import com.example.audio.soundfield.dsp.WallTransmissionFilter;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class WallTransmissionFilterTest {
    @Test
    public void oneWallOrdersLowAboveMidAboveHigh() {
        float low = ratioAt(100f, false, 0.445f, 0.259f, 2800f);
        float mid = ratioAt(1000f, false, 0.445f, 0.259f, 2800f);
        float high = ratioAt(6000f, false, 0.445f, 0.259f, 2800f);

        assertTrue("low=" + low, low >= 0.35f && low <= 0.50f);
        assertTrue("mid=" + mid + " low=" + low, mid < low);
        assertTrue("high=" + high + " mid=" + mid, high < mid * 0.70f);
    }

    @Test
    public void subwooferUsesLowTransmission() {
        float ratio = ratioAt(80f, true, 0.445f, 0.259f, 2800f);
        assertEquals(0.445f, ratio, 0.03f);
    }

    @Test
    public void highSampleRatesKeepBandOrderingFinite() {
        for (float sampleRate : new float[]{96_000f, 192_000f}) {
            float low = ratioAt(sampleRate, 100f, false, 0.445f, 0.259f, 2800f);
            float high = ratioAt(sampleRate, 6000f, false, 0.445f, 0.259f, 2800f);
            assertTrue(Float.isFinite(low));
            assertTrue(Float.isFinite(high));
            assertTrue("sr=" + sampleRate + " low=" + low + " high=" + high,
                    high < low);
        }
    }

    @Test
    public void resetAndNonFiniteInputAreSilent() {
        WallTransmissionFilter filter = new WallTransmissionFilter();
        filter.configure(48_000f);
        filter.setHighCutoff(2800f);
        for (int i = 0; i < 4096; i++) {
            filter.process(i == 0 ? 1f : 0f, false, 0.445f, 0.259f);
        }
        filter.reset();

        assertEquals(0f, filter.process(0f, false, 0.445f, 0.259f), 0f);
        assertEquals(0f, filter.process(Float.NaN, false, 0.445f, 0.259f), 0f);
    }

    private static float ratioAt(
            float frequency, boolean subwoofer, float lowGain, float midGain, float cutoff) {
        return ratioAt(48_000f, frequency, subwoofer, lowGain, midGain, cutoff);
    }

    private static float ratioAt(
            float sampleRate,
            float frequency,
            boolean subwoofer,
            float lowGain,
            float midGain,
            float cutoff) {
        WallTransmissionFilter filter = new WallTransmissionFilter();
        filter.configure(sampleRate);
        filter.setHighCutoff(cutoff);
        int samples = Math.round(sampleRate * 0.5f);
        int discard = Math.round(sampleRate * 0.1f);
        double inputEnergy = 0;
        double outputEnergy = 0;
        for (int i = 0; i < samples; i++) {
            float input = (float) Math.sin(2.0 * Math.PI * frequency * i / sampleRate);
            float output = filter.process(input, subwoofer, lowGain, midGain);
            if (i >= discard) {
                inputEnergy += input * (double) input;
                outputEnergy += output * (double) output;
            }
        }
        return (float) Math.sqrt(outputEnergy / Math.max(1e-12, inputEnergy));
    }
}
