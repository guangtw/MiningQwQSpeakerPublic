package com.example.audio.soundfield.propagation;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.RaycastContext;

import java.util.IdentityHashMap;
import java.util.List;

/**
 * 客户端世界探测：碰撞外形 / 视觉外形双通道 clip（对齐 Channel outline/visual 思路）。
 */
public final class WorldProbe implements RayEnvironment {
    public enum ShapeMode {
        COLLISION,
        VISUAL
    }

    private final ClientWorld world;
    // A new probe is constructed for every propagation pass, so data-pack changes cannot leave stale tags.
    private final IdentityHashMap<BlockState, AcousticMaterial> materials = new IdentityHashMap<>();

    public WorldProbe(ClientWorld world) {
        this.world = world;
    }

    public ClientWorld world() {
        return world;
    }

    public boolean isReady() {
        return world != null;
    }

    public BlockHitResult clipBlocks(Vec3d from, Vec3d to, ShapeMode mode) {
        if (world == null || from == null || to == null) {
            return miss(to != null ? to : Vec3d.ZERO);
        }
        try {
            Entity entity = resolveEntity();
            if (entity == null) {
                return miss(to);
            }
            // RaycastContext 要求非 null ShapeType / entity；旧崩溃：NPE at ClipContext.<init>
            RaycastContext.ShapeType shapeType = mode == ShapeMode.VISUAL
                    ? RaycastContext.ShapeType.VISUAL
                    : RaycastContext.ShapeType.COLLIDER;
            if (shapeType == null) {
                return miss(to);
            }
            RaycastContext ctx = new RaycastContext(
                    from,
                    to,
                    shapeType,
                    RaycastContext.FluidHandling.NONE,
                    entity);
            BlockHitResult hit = world.raycast(ctx);
            return hit != null ? hit : miss(to);
        } catch (Throwable t) {
            // 世界卸载 / 区块撕裂 / 关服窗口：探测失败当 miss，绝不能打穿音频/渲染线程
            return miss(to);
        }
    }

    public boolean canSee(Vec3d from, Vec3d to, ShapeMode mode) {
        BlockHitResult hit = clipBlocks(from, to, mode);
        return hit.getType() == HitResult.Type.MISS;
    }

    public boolean visibleFromSurface(HitPoint surface, Vec3d source) {
        Direction n = surface.face;
        Vec3d start = new Vec3d(surface.x + n.getOffsetX() * 0.002,
                surface.y + n.getOffsetY() * 0.002, surface.z + n.getOffsetZ() * 0.002);
        BlockHitResult hit = clipBlocks(start, source, ShapeMode.COLLISION);
        return hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(BlockPos.ofFloored(source));
    }

    public AcousticMaterial materialAt(BlockPos pos) {
        if (world == null || pos == null) {
            return AcousticMaterial.NEUTRAL;
        }
        try {
            BlockState st = world.getBlockState(pos);
            return materials.computeIfAbsent(st, MaterialTable::profileOf);
        } catch (Throwable t) {
            return AcousticMaterial.NEUTRAL;
        }
    }

    /**
     * 沿有限线段累积实际碰撞形状的材料厚度；绝不触发区块加载。
     */
    public OcclusionPath traceOcclusion(Vec3d from, Vec3d to) {
        if (world == null || from == null || to == null) return OcclusionPath.clear();
        OcclusionAccumulator accumulator = new OcclusionAccumulator();
        BlockPos sourceBlock = BlockPos.ofFloored(from);
        try {
            VoxelRayWalker.walk(from, to, 192, (x, y, z) -> {
                BlockPos pos = new BlockPos(x, y, z);
                // 辐射体柜体占据声源自身单元，它不是声源与听者之间的墙。
                if (pos.equals(sourceBlock)) return true;
                try {
                    if (!world.isChunkLoaded(x >> 4, z >> 4)) {
                        // 传播线程不得加载区块；用一格中性材料保守封口。
                        accumulator.add(AcousticMaterial.NEUTRAL, 1f);
                        return false;
                    }
                    BlockState state = world.getBlockState(pos);
                    if (state.isAir()) return true;
                    VoxelShape shape = state.getCollisionShape(world, pos);
                    if (shape.isEmpty()) return true;
                    List<Box> boxes = shape.getBoundingBoxes().stream()
                            .map(box -> box.offset(pos))
                            .toList();
                    float length = RayBoxIntervals.totalLength(from, to, boxes);
                    accumulator.add(materials.computeIfAbsent(state, MaterialTable::profileOf), length);
                    return !accumulator.isSaturated();
                } catch (Throwable ignored) {
                    accumulator.add(AcousticMaterial.NEUTRAL, 1f);
                    return false;
                }
            });
        } catch (Throwable ignored) {
            accumulator.add(AcousticMaterial.NEUTRAL, 1f);
        }
        return accumulator.build();
    }

    public boolean inFluidAt(Vec3d pos) {
        if (world == null || pos == null) {
            return false;
        }
        try {
            return !world.getBlockState(BlockPos.ofFloored(pos)).getFluidState().isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    private static Entity resolveEntity() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            return null;
        }
        if (client.player != null) {
            return client.player;
        }
        return client.getCameraEntity();
    }

    private static BlockHitResult miss(Vec3d to) {
        return BlockHitResult.createMissed(to, Direction.UP, BlockPos.ofFloored(to));
    }
}
