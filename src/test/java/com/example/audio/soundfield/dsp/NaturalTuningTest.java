package com.example.audio.soundfield.dsp;

import com.example.audio.SoundProfile;
import com.example.audio.soundfield.RadiatorRole;
import org.junit.Test;
import static org.junit.Assert.*;

public class NaturalTuningTest {
    @Test public void impulseAndStereoPeaksHaveOneSharedDelay() {
        var limiter = new LookaheadLimiter(48);
        for (int pass=0; pass<2; pass++) {
            for (int i=0; i<48; i++) assertEquals(0f, limiter.process(i==0 ? 0.5f : 0), 0);
            assertEquals(0.5f, limiter.process(0), 0);
            limiter.reset();
        }
        float[] pair = new float[2];
        for (int i=0; i<=48; i++) {
            limiter.processStereo(i==0 ? 9 : 0, i==0 ? -3 : 0, pair);
            if (i<48) assertEquals(0f, pair[0], 0);
        }
        assertTrue(pair[0] > 0.6f && pair[0] <= 0.981f);
        assertEquals(-3f, pair[0]/pair[1], 0.0001f);
    }

    private static double level(RadiatorRole role, SoundProfile profile, int frequency, float subBlend) {
        var band = new RoleBandProcessor();
        band.configure(48000, role, 120, 3000, profile);
        band.setCompanionBlend(subBlend, 0);
        double energy = 0;
        for (int i=0; i<48000; i++) {
            float out = band.process(0.12f*(float)Math.sin(2*Math.PI*frequency*i/48000));
            if (i>=24000) energy += out*out;
        }
        return Math.sqrt(energy/24000);
    }

    @Test public void crossoverHandoffNeverNullsTheMainCabinet() {
        double full = level(RadiatorRole.LINE_ARRAY, SoundProfile.FULL, 95, 0);
        double half = level(RadiatorRole.LINE_ARRAY, SoundProfile.FULL, 95, .5f);
        double crossed = level(RadiatorRole.LINE_ARRAY, SoundProfile.FULL, 95, 1);
        assertEquals(.75, half/full, .015);
        assertEquals(.50, crossed/full, .015);
    }

    @Test public void bassPunchAndExtensionAreDistinctContours() {
        var sub = RadiatorRole.SUBWOOFER;
        assertTrue(level(sub, SoundProfile.DEVIALET_BASS, 38, 0)
                > level(sub, SoundProfile.BASS_HEAVY, 38, 0)*1.11);
        assertTrue(level(sub, SoundProfile.BASS_HEAVY, 75, 0)
                > level(sub, SoundProfile.DEVIALET_BASS, 75, 0)*1.11);
    }

    @Test public void diamondRelaxesSibilanceButKeepsAir() {
        var high = RadiatorRole.TWEETER;
        assertTrue(level(high, SoundProfile.DIAMOND_TWEETER_BW, 5800, 0)
                < level(high, SoundProfile.TREBLE, 5800, 0)*.92);
        assertTrue(level(high, SoundProfile.DIAMOND_TWEETER_BW, 15500, 0)
                > level(high, SoundProfile.TREBLE, 15500, 0));
    }
}
