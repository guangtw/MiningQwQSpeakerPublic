package com.example.mixin;

import com.example.client.render.BrowserPixelUpload;
import com.mojang.renderpearl.api.textures.GpuTexture;
import de.keksuccino.rinku.RinkuRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.nio.ByteBuffer;

/** Rinku uploads into a sampleable image. Stage history also needs to copy from it on Vulkan. */
@Mixin(value = RinkuRenderer.class, remap = false)
abstract class RinkuCopySourceMixin {
    @ModifyArg(method = "onPaint(Ljava/nio/ByteBuffer;II)V", index = 1, at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/device/GpuDevice;createTexture(Ljava/lang/String;ILcom/mojang/renderpearl/api/GpuFormat;IIII)Lcom/mojang/renderpearl/api/textures/GpuTexture;"))
    private int miningqwq$allowStageHistoryCopy(int usage) {
        return usage | GpuTexture.USAGE_COPY_SRC;
    }

    // Optional fast path on the bundled 26.3 renderer. Never alter the
    // renderer's own texture lifetime, upload, allocation or error paths.
    @Inject(method="convertBgraToRgba(Ljava/nio/ByteBuffer;IIIIILjava/nio/ByteBuffer;)Ljava/nio/ByteBuffer;",
            at=@At("HEAD"),cancellable=true,require=0)
    private static void miningqwq$packRows(ByteBuffer source,int stride,int x,int y,int width,int height,
                                          ByteBuffer buffer,CallbackInfoReturnable<ByteBuffer> result) {
        if (BrowserPixelUpload.copyRows(source,stride,x,y,width,height,buffer))
            result.setReturnValue(buffer);
    }
}
