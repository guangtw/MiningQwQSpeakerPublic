package com.example.audio.soundfield.propagation;

import org.junit.Test;

import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class AcousticMaterialTest {

    @Test
    public void constructorClampsAndSanitizesEveryCoefficient() {
        AcousticMaterial material = new AcousticMaterial(
                null, Float.NaN, 2f, Float.NEGATIVE_INFINITY,
                -1f, Float.POSITIVE_INFINITY, -3f, 99f);

        assertEquals(AcousticMaterial.Family.NEUTRAL, material.family());
        assertEquals(0.05f, material.absorption(), 0f);
        assertEquals(1f, material.roughness(), 0f);
        assertEquals(0.8f, material.hfReflect(), 0f);
        assertEquals(0f, material.mass(), 0f);
        assertEquals(0.5f, material.lowLoss(), 0f);
        assertEquals(0f, material.midLoss(), 0f);
        assertEquals(4f, material.highLoss(), 0f);
    }

    @Test
    public void everyFamilyHasStableDebugId() {
        for (AcousticMaterial.Family family : AcousticMaterial.Family.values()) {
            assertFalse(family.id().isBlank());
            assertEquals(family.id(), family.id().toLowerCase(Locale.ROOT));
        }
    }
}
