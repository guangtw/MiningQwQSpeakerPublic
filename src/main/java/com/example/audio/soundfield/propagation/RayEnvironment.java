package com.example.audio.soundfield.propagation;

import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

/** The same ray solver can sample loaded blocks and deterministic test geometry. */
public interface RayEnvironment {
    boolean isReady();
    boolean inFluidAt(Vec3d pos);
    BlockHitResult clipBlocks(Vec3d from, Vec3d to, WorldProbe.ShapeMode mode);
    AcousticMaterial materialAt(BlockPos pos);
    boolean visibleFromSurface(HitPoint surface, Vec3d source);
}
