package com.example.audio.soundfield.dsp;

import com.example.audio.SoundProfile;
import com.example.audio.soundfield.RadiatorRole;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** 以稳态正弦响应约束人声预设的保守、宽带音色轮廓。 */
public class RoleBandProcessorVocalProfileTest {
    private static final float SAMPLE_RATE = 48000f;

    @Test
    public void vocalProfileReducesLowMidMaskingWithoutThinningBass() {
        assertEquals("vocal clarity must come from contour, not a louder preset",
                1f, SoundProfile.VOCAL.getVolumeModifier(), 0f);

        float bassRatio = responseRatio(120f);
        float muddyLowMidRatio = responseRatio(350f);

        assertTrue("vocal preset should preserve the mix foundation, ratio=" + bassRatio,
                bassRatio >= 0.94f && bassRatio <= 1.02f);
        assertTrue("vocal preset should apply a gentle 300-600 Hz cleanup, ratio=" + muddyLowMidRatio,
                muddyLowMidRatio >= 0.80f && muddyLowMidRatio <= 0.92f);
    }

    @Test
    public void vocalProfileAddsPresenceWithoutExaggeratingSibilance() {
        float presenceRatio = responseRatio(3000f);
        float sibilanceRatio = responseRatio(6000f);
        float airRatio = responseRatio(10000f);

        assertTrue("vocal preset should lift the speech-presence region modestly, ratio=" + presenceRatio,
                presenceRatio >= 1.07f && presenceRatio <= 1.20f);
        assertTrue("vocal preset should not turn 4-7 kHz into a harsh spotlight, ratio=" + sibilanceRatio,
                sibilanceRatio >= 0.90f && sibilanceRatio <= 1.06f);
        assertTrue("vocal preset should keep the top octave controlled, ratio=" + airRatio,
                airRatio >= 0.84f && airRatio <= 1.02f);
    }

    private static float responseRatio(float frequencyHz) {
        float vocal = steadyStateRms(SoundProfile.VOCAL, frequencyHz);
        float full = steadyStateRms(SoundProfile.FULL, frequencyHz);
        return vocal / Math.max(1e-7f, full);
    }

    private static float steadyStateRms(SoundProfile profile, float frequencyHz) {
        RoleBandProcessor processor = new RoleBandProcessor();
        processor.configure(SAMPLE_RATE, RadiatorRole.SURROUND, 90f, 2500f, profile);
        processor.setCompanionBlend(0f, 0f);

        int warmupSamples = 12000;
        int measuredSamples = 36000;
        double squareSum = 0.0;
        for (int i = 0; i < warmupSamples + measuredSamples; i++) {
            float input = (float) Math.sin(2.0 * Math.PI * frequencyHz * i / SAMPLE_RATE);
            float output = processor.process(input);
            if (i >= warmupSamples) {
                squareSum += output * output;
            }
        }
        return (float) Math.sqrt(squareSum / measuredSamples);
    }
}
