package com.example.mixin;

import com.mojang.renderpearl.api.textures.GpuTexture;
import de.keksuccino.rinku.RinkuRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Rinku uploads into a sampleable image. Stage history also needs to copy from it on Vulkan. */
@Mixin(value = RinkuRenderer.class, remap = false)
abstract class RinkuCopySourceMixin {
    @ModifyArg(method = "onPaint(Ljava/nio/ByteBuffer;II)V", index = 1, at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/device/GpuDevice;createTexture(Ljava/lang/String;ILcom/mojang/renderpearl/api/GpuFormat;IIII)Lcom/mojang/renderpearl/api/textures/GpuTexture;"))
    private int miningqwq$allowStageHistoryCopy(int usage) {
        return usage | GpuTexture.USAGE_COPY_SRC;
    }
}
