package com.example.audio.soundfield.propagation;

import com.example.util.LoadedRay;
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
    private final LoadedRay.Columns columns;

    public WorldProbe(ClientWorld world) {
        this.world = world;
        this.columns = (x,z) -> world!=null && world.isChunkLoaded(x,z);
    }

    public ClientWorld world() {
        return world;
    }

    public boolean isReady() {
        return world != null;
    }

    public BlockHitResult clipBlocks(Vec3d from, Vec3d to, ShapeMode mode) {
        return cast(from,to,mode,false);
    }

    // A bounce may hit a known surface before an unloaded column. A
    // line-of-sight check, however, must cover the entire segment.
    private BlockHitResult cast(Vec3d from, Vec3d to, ShapeMode mode, boolean visibility) {
        if (world == null || from == null || to == null) {
            return visibility ? null : miss(to != null ? to : Vec3d.ZERO);
        }
        try {
            Entity entity = resolveEntity();
            if (entity == null) {
                return visibility ? null : miss(to);
            }
            // RaycastContext 要求非 null ShapeType / entity；旧崩溃：NPE at ClipContext.<init>
            RaycastContext.ShapeType shapeType = mode == ShapeMode.VISUAL
                    ? RaycastContext.ShapeType.VISUAL
                    : RaycastContext.ShapeType.COLLIDER;
            if (shapeType == null) {
                return visibility ? null : miss(to);
            }
            double limit=LoadedRay.fraction(from.x,from.z,to.x,to.z,columns);
            if (visibility && limit<1) return null;
            if (limit<=0) return miss(to);
            RaycastContext ctx = new RaycastContext(
                    from,
                    limit==1 ? to : from.lerp(to,limit),
                    shapeType,
                    RaycastContext.FluidHandling.NONE,
                    entity);
            BlockHitResult hit = world.raycast(ctx);
            if (hit==null) return visibility ? null : miss(to);
            return limit<1 && hit.getType()==HitResult.Type.MISS ? miss(to) : hit;
        } catch (Throwable t) {
            // No usable hit or verified line of sight during world teardown.
            return visibility ? null : miss(to);
        }
    }

    public boolean canSee(Vec3d from, Vec3d to, ShapeMode mode) {
        BlockHitResult hit = cast(from,to,mode,true);
        return hit!=null && hit.getType()==HitResult.Type.MISS;
    }

    public boolean visibleFromSurface(HitPoint surface, Vec3d source) {
        Direction n = surface.face;
        Vec3d start = new Vec3d(surface.x + n.getOffsetX() * 0.002,
                surface.y + n.getOffsetY() * 0.002, surface.z + n.getOffsetZ() * 0.002);
        BlockHitResult hit = cast(start,source,ShapeMode.COLLISION,true);
        return hit!=null && (hit.getType()==HitResult.Type.MISS || hit.getBlockPos().equals(BlockPos.ofFloored(source)));
    }

    public AcousticMaterial materialAt(BlockPos pos) {
        if (world == null || pos == null) {
            return AcousticMaterial.NEUTRAL;
        }
        try {
            if (!columns.has(pos.getX()>>4,pos.getZ()>>4)) return AcousticMaterial.NEUTRAL;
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
            var cell=BlockPos.ofFloored(pos);
            return columns.has(cell.getX()>>4,cell.getZ()>>4) && !world.getBlockState(cell).getFluidState().isEmpty();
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
