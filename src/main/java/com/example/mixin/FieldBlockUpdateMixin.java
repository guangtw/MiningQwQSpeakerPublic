package com.example.mixin;

import com.example.client.render.field.FieldInstallations;
import net.minecraft.block.BlockState;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(WorldRenderer.class)
abstract class FieldBlockUpdateMixin {
    @Inject(method="updateBlock", at=@At("HEAD"))
    private void miningqwq$indexFieldModel(BlockView view, BlockPos pos, BlockState before,
                                            BlockState after, int flags, CallbackInfo ci) {
        if (view instanceof ClientWorld world) FieldInstallations.changed(world,pos,before,after);
    }
}
