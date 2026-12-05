package com.example.audio.soundfield.propagation;

import net.minecraft.sound.SoundEvent;

final class StepSoundPath {
    private StepSoundPath() {}

    static String of(SoundEvent sound) {
        return sound.getId().getPath();
    }
}
