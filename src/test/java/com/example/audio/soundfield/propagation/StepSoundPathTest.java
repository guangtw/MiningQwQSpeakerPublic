package com.example.audio.soundfield.propagation;

import net.minecraft.sound.SoundEvent;
import net.minecraft.util.Identifier;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class StepSoundPathTest {
    @Test
    public void materialClassifierReceivesOriginalStepEventPathEvenForUnregisteredEvents() {
        SoundEvent step = SoundEvent.of(Identifier.of("fixture", "block.bamboo.step"));
        assertEquals("block.bamboo.step", StepSoundPath.of(step));
    }
}
