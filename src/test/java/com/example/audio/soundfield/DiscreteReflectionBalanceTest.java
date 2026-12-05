package com.example.audio.soundfield;

import com.example.audio.soundfield.dsp.DiscreteReflectionBalance;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DiscreteReflectionBalanceTest {
    @Test
    public void suppliedCaveSlapStaysBelowPreviouslyQuietBalance() {
        float wet = 0.42f;
        float currentQuiet = 0.038f + 0.022f * wet;
        float balanced = DiscreteReflectionBalance.slapMix(wet);

        assertEquals(0.04156f, balanced, 1.0e-6f);
        assertTrue(balanced < currentQuiet);
    }

    @Test
    public void distantWallLiftIsModerateAndInputsAreBounded() {
        assertEquals(0.2204f, DiscreteReflectionBalance.distantWallMix(0.42f), 1.0e-6f);
        assertEquals(DiscreteReflectionBalance.distantWallMix(0f),
                DiscreteReflectionBalance.distantWallMix(Float.NaN), 0f);
        assertEquals(DiscreteReflectionBalance.distantWallMix(1f),
                DiscreteReflectionBalance.distantWallMix(3f), 0f);
    }
}
