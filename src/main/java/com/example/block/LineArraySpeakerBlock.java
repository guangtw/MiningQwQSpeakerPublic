package com.example.block;

import com.example.util.LoadedWorldAccess;
import com.example.audio.SpeakerType;
import net.minecraft.block.Block;
import net.minecraft.block.BlockEntityProvider;
import net.minecraft.block.BlockRenderType;
import net.minecraft.block.BlockState;
import net.minecraft.block.ShapeContext;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.screen.NamedScreenHandlerFactory;
import net.minecraft.state.StateManager;
import net.minecraft.state.property.EnumProperty;
import net.minecraft.state.property.IntProperty;
import net.minecraft.state.property.Properties;
import net.minecraft.util.ActionResult;
import net.minecraft.util.BlockMirror;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.BlockView;
import net.minecraft.world.World;
import org.jetbrains.annotations.Nullable;

/**
 * 线阵音响 — 可垂直堆叠的吊挂式线阵列柜。
 *
 * <p>渲染策略（性能关键）：所有柜体走 {@link BlockRenderType#MODEL} 区块烘焙，姿态由
 * {@code LAYER} 属性（0=顶层）编码进 blockstate。自定义模型在烘焙时按 facing+layer
 * 计算姿态并预烘焙成静态 quads，运行时走 vanilla {@code getQuads} 快速路径，性能与
 * 低音炮同级。
 *
 * <p>弯曲参数固定：每层下倾 6°、从第 2 层起弯（{@link #CURVE_START_LAYER}）。
 */
public class LineArraySpeakerBlock extends Block implements BlockEntityProvider {
    public static final EnumProperty<Direction> FACING = Properties.HORIZONTAL_FACING;

    /** 列最大层数（高度上限，0..6 = 7 层）。 */
    public static final int MAX_LAYERS = 7;

    /** 模块在列中的层号（0=顶层）。决定该柜的倾角/弧位移姿态。 */
    public static final IntProperty LAYER = IntProperty.of("layer", 0, MAX_LAYERS - 1);

    /** 每层下倾角度（度），固定。 */
    public static final int TILT_STEP_DEG = LineArrayPose.TILT_STEP_DEG;

    /** 从第几层开始弯（0=顶层），固定。 */
    public static final int CURVE_START_LAYER = LineArrayPose.CURVE_START_LAYER;

    public LineArraySpeakerBlock(Settings settings) {
        super(settings);
        setDefaultState(getStateManager().getDefaultState()
                .with(FACING, Direction.NORTH)
                .with(LAYER, 0));
    }

    @Override
    protected void appendProperties(StateManager.Builder<Block, BlockState> builder) {
        builder.add(FACING, LAYER);
    }

    @Nullable
    @Override
    public BlockState getPlacementState(ItemPlacementContext ctx) {
        // 默认：格栅朝向玩家（与环绕/高音一致）。桁架 FACING 不代表观众方向，禁止强制继承。
        Direction facing = ctx.getHorizontalPlayerFacing().getOpposite();
        BlockPos pos = ctx.getBlockPos();
        var world = ctx.getWorld();

        // 垂直堆叠同一列：必须与已有柜体朝向一致（否则无法成列 / 弯折错乱）
        for (Direction dir : new Direction[] { Direction.DOWN, Direction.UP }) {
            BlockState stacked = world.getBlockState(pos.offset(dir));
            if (stacked.isOf(this) && stacked.contains(FACING)) {
                facing = stacked.get(FACING);
                return getDefaultState().with(FACING, facing).with(LAYER, 0);
            }
        }

        // 吊在桁架下：仍用玩家朝向，只是位置落在桁架下方格（由点击面决定）
        return getDefaultState().with(FACING, facing).with(LAYER, 0);
    }

    @Override
    protected BlockState rotate(BlockState state, BlockRotation rotation) {
        return state.with(FACING, rotation.rotate(state.get(FACING)));
    }

    @Override
    protected BlockState mirror(BlockState state, BlockMirror mirror) {
        return state.rotate(mirror.getRotation(state.get(FACING)));
    }

    @Override
    public void onBlockAdded(BlockState state, World world, BlockPos pos, BlockState oldState, boolean notify) {
        super.onBlockAdded(state, world, pos, oldState, notify);
        if (!world.isClient()) {
            refreshColumnLayers(world, pos);
            // Refresh scaffold hang plate / coupling arms around this speaker
            for (Direction d : Direction.values()) {
                ScaffoldBlock.refreshConnections(world, pos.offset(d));
            }
        }
    }

    @Override
    public void onStateReplaced(BlockState state, World world, BlockPos pos, BlockState newState, boolean moved) {
        // 真拆除：先清音箱运行时（须在 super 移除 BE 前）
        SpeakerBlockEntity.handleStateReplaced(world, pos, state, newState);
        super.onStateReplaced(state, world, pos, newState, moved);
        if (!world.isClient() && !state.isOf(newState.getBlock())) {
            // Refresh remaining column above/below the removed unit
            refreshColumnLayers(world, pos.up());
            refreshColumnLayers(world, pos.down());
            for (Direction d : Direction.values()) {
                ScaffoldBlock.refreshConnections(world, pos.offset(d));
            }
        }
    }

    /** Line-array wedge: 2 wide × 1 tall; front tall → rear short. Authored NORTH. */
    private static VoxelShape shapeFor(BlockState state) {
        return HorizontalFacingShapes.cuboidFacingNorth(-8, 0.2, 0.25, 24, 15.8, 13.8, state.get(FACING));
    }

    @Override
    public VoxelShape getOutlineShape(BlockState state, BlockView world, BlockPos pos, ShapeContext context) {
        return shapeFor(state);
    }

    @Override
    public VoxelShape getCollisionShape(BlockState state, BlockView world, BlockPos pos, ShapeContext context) {
        return shapeFor(state);
    }

    @Override
    public BlockEntity createBlockEntity(BlockPos pos, BlockState state) {
        SpeakerBlockEntity entity = new SpeakerBlockEntity(ModBlocks.SPEAKER_BLOCK_ENTITY, pos, state);
        entity.initializeSpeakerType(SpeakerType.LINE_ARRAY);
        return entity;
    }

    @Override
    protected BlockRenderType getRenderType(BlockState state) {
        // All line-array modules render through the chunk mesh (MODEL). The custom
        // LineArrayBakedModel reads the LAYER property at bake time to pre-bake the pose.
        return BlockRenderType.MODEL;
    }

    @Override
    protected ActionResult onUse(BlockState state, World world, BlockPos pos, PlayerEntity player, BlockHitResult hit) {
        if (!world.isClient()) {
            BlockEntity blockEntity = LoadedWorldAccess.getBlockEntity(world, pos);
            if (blockEntity instanceof NamedScreenHandlerFactory factory) {
                player.openHandledScreen(factory);
            }
        }
        return ActionResult.SUCCESS;
    }

    /**
     * Recompute {@link #LAYER} for every module in the vertical column containing {@code pos}.
     * The top module of the column gets layer 0; each module below increments by one.
     * Safe to call with non-line-array positions (no-op).
     */
    public static void refreshColumnLayers(World world, BlockPos pos) {
        if (world == null || world.isClient() || pos == null) {
            return;
        }
        BlockPos seedPos = findColumnSeed(world, pos);
        if (seedPos == null) {
            return;
        }

        // onBlockAdded may run before the newly placed BlockEntity is available. LAYER is a
        // blockstate/render concern, so derive the complete column from blockstates only.
        Direction facing = world.getBlockState(seedPos).get(FACING);
        BlockPos top = seedPos;
        while (top.getY() < world.getTopYInclusive()) {
            BlockPos above = top.up();
            if (!isColumnUnit(world.getBlockState(above), facing)) {
                break;
            }
            top = above;
        }

        for (int layer = 0; layer < MAX_LAYERS; layer++) {
            BlockPos unitPos = top.down(layer);
            BlockState state = world.getBlockState(unitPos);
            if (!isColumnUnit(state, facing)) {
                break;
            }
            if (state.get(LAYER) != layer) {
                world.setBlockState(unitPos, state.with(LAYER, layer), Block.NOTIFY_LISTENERS);
            }
        }
    }

    @Nullable
    private static BlockPos findColumnSeed(World world, BlockPos pos) {
        for (BlockPos candidate : new BlockPos[] { pos, pos.up(), pos.down() }) {
            BlockState state = world.getBlockState(candidate);
            if (state.getBlock() instanceof LineArraySpeakerBlock && state.contains(FACING)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean isColumnUnit(BlockState state, Direction facing) {
        return state.getBlock() instanceof LineArraySpeakerBlock
                && state.contains(FACING)
                && state.get(FACING) == facing;
    }
}
