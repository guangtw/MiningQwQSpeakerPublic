package com.example.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.sound.SoundEngine;
import org.lwjgl.openal.ALC10;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** SoundSystem skips close() if startup never completed. A device can disappear
 * between alcOpenDevice and alcCreateContext, leaving a live native backend on exit. */
@Mixin(SoundEngine.class)
abstract class SoundContextFailureMixin {
    @Shadow private long devicePointer;
    @Shadow private long contextPointer;

    // The second ALC check follows context creation, before alcMakeContextCurrent.
    // Preserve the error and vanilla recovery. Only release this failed attempt.
    @ModifyExpressionValue(method = "init", at = @At(value = "INVOKE", ordinal = 1,
            target = "Lnet/minecraft/client/sound/AlUtil;checkAlcErrors(JLjava/lang/String;)Z"))
    private boolean miningqwq$closeFailedContext(boolean failed) {
        if (!failed) return false;
        if (contextPointer != 0) {
            ALC10.alcDestroyContext(contextPointer);
            contextPointer = 0;
        }
        if (devicePointer != 0) {
            ALC10.alcCloseDevice(devicePointer);
            devicePointer = 0;
        }
        return true;
    }
}
