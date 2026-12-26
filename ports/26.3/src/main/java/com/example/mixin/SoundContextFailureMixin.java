package com.example.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.blaze3d.audio.Library;
import org.lwjgl.openal.ALC10;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** SoundSystem skips close() if startup never completed. A device can disappear
 * between alcOpenDevice and alcCreateContext, leaving a live native backend on exit. */
@Mixin(Library.class)
abstract class SoundContextFailureMixin {
    @Shadow private long currentDevice;
    @Shadow private long context;

    // The second ALC check follows context creation, before alcMakeContextCurrent.
    // Preserve the error and vanilla recovery. Only release this failed attempt.
    @ModifyExpressionValue(method = "init", at = @At(value = "INVOKE", ordinal = 1,
            target = "Lcom/mojang/blaze3d/audio/OpenAlUtil;checkALCError(JLjava/lang/String;)Z"))
    private boolean miningqwq$closeFailedContext(boolean failed) {
        if (!failed) return false;
        if (context != 0) {
            ALC10.alcDestroyContext(context);
            context = 0;
        }
        if (currentDevice != 0) {
            ALC10.alcCloseDevice(currentDevice);
            currentDevice = 0;
        }
        return true;
    }
}
