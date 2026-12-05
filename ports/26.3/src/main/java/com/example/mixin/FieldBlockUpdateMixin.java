package com.example.mixin;

import com.example.client.render.field.FieldInstallations;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientLevel.class)
abstract class FieldBlockUpdateMixin {
    @Inject(method="sendBlockUpdated", at=@At("HEAD"))
    private void miningqwq$indexFieldModel(BlockPos pos, BlockState before,
                                            BlockState after, int flags, CallbackInfo ci) {
        FieldInstallations.changed((ClientLevel)(Object)this,pos,before,after);
    }
}
