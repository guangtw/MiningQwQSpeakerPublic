package com.example.block;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.ShapeContext;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.state.StateManager;
import net.minecraft.state.property.BooleanProperty;
import net.minecraft.state.property.EnumProperty;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.util.shape.VoxelShapes;
import net.minecraft.world.BlockView;
import net.minecraft.world.World;
import net.minecraft.world.WorldView;
import org.jetbrains.annotations.Nullable;

/**
 * 演唱会铝合金箱型桁架（Box Truss）—— 单格 1×1×1，铁轨式形状切换。
 *
 * <ul>
 *   <li>横向连通 → 横向桁架（NS / EW）</li>
 *   <li>纵向连通 → 纵向桁架（vertical 开端变体）</li>
 *   <li>边角两向 → 对应 corner 形状</li>
 *   <li>无悬空耦合臂；吊点板仅在格内底部</li>
 * </ul>
 */
public class ScaffoldBlock extends Block {
    public static final EnumProperty<ScaffoldShape> SHAPE = EnumProperty.of("shape", ScaffoldShape.class);
    /** True when stacked with scaffold above. */
    public static final BooleanProperty UP = Properties.UP;
    /** True when stacked with scaffold below (not hang speaker). */
    public static final BooleanProperty DOWN = Properties.DOWN;
    /** True when a speaker or lamp is directly below — shows in-cell hang plate. */
    public static final BooleanProperty HANG = BooleanProperty.of("hang");

    private static final double INSET = 2.5;
    private static final double CHORD = 2.0;

    private static final VoxelShape OUTLINE = Block.createCuboidShape(0.5, 0.0, 0.5, 15.5, 16.0, 15.5);
    private static final VoxelShape COLLISION_VERTICAL = buildVerticalCollision();
    private static final VoxelShape COLLISION_NS = buildNsCollision();
    private static final VoxelShape COLLISION_EW = buildEwCollision();
    private static final VoxelShape[] COLLISIONS = buildCollisions();

    private static VoxelShape[] buildCollisions() {
        VoxelShape[] shapes = new VoxelShape[ScaffoldShape.values().length];
        for (ScaffoldShape shape : ScaffoldShape.values()) {
            shapes[shape.ordinal()] = switch (shape) {
                case VERTICAL -> COLLISION_VERTICAL;
                case NS -> COLLISION_NS;
                case EW -> COLLISION_EW;
                default -> jointCollision(shape.sockets());
            };
        }
        return shapes;
    }

    private static VoxelShape jointCollision(String sockets) {
        VoxelShape shape = VoxelShapes.empty();
        for (double y : new double[]{2.5, 11.5}) {
            for (double p : new double[]{2.5, 11.5}) {
                for (char arm : sockets.toCharArray()) {
                    shape = VoxelShapes.union(shape, switch (arm) {
                        case 'n' -> Block.createCuboidShape(p, y, 0, p+2, y+2, 13.5);
                        case 's' -> Block.createCuboidShape(p, y, 2.5, p+2, y+2, 16);
                        case 'e' -> Block.createCuboidShape(2.5, y, p, 16, y+2, p+2);
                        case 'w' -> Block.createCuboidShape(0, y, p, 13.5, y+2, p+2);
                        default -> throw new IllegalArgumentException(sockets);
                    });
                }
            }
        }
        return shape;
    }

    public ScaffoldBlock(Settings settings) {
        super(settings);
        setDefaultState(getStateManager().getDefaultState()
                .with(SHAPE, ScaffoldShape.VERTICAL)
                .with(UP, false)
                .with(DOWN, false)
                .with(HANG, false));
    }

    private static VoxelShape buildVerticalCollision() {
        VoxelShape shape = VoxelShapes.empty();
        double i0 = INSET;
        double i1 = INSET + CHORD;
        double i2 = 16.0 - INSET - CHORD;
        double i3 = 16.0 - INSET;
        shape = VoxelShapes.union(shape, Block.createCuboidShape(i0, 0, i0, i1, 16, i1));
        shape = VoxelShapes.union(shape, Block.createCuboidShape(i2, 0, i0, i3, 16, i1));
        shape = VoxelShapes.union(shape, Block.createCuboidShape(i0, 0, i2, i1, 16, i3));
        shape = VoxelShapes.union(shape, Block.createCuboidShape(i2, 0, i2, i3, 16, i3));
        shape = VoxelShapes.union(shape, Block.createCuboidShape(i0, 0, i0, i3, 1.2, i3));
        shape = VoxelShapes.union(shape, Block.createCuboidShape(i0, 14.8, i0, i3, 16, i3));
        shape = VoxelShapes.union(shape, Block.createCuboidShape(i0, 7.4, i0, i3, 8.6, i3));
        return shape;
    }

    private static VoxelShape buildNsCollision() {
        VoxelShape shape = VoxelShapes.empty();
        double i0 = INSET;
        double i1 = INSET + CHORD;
        double i2 = 16.0 - INSET - CHORD;
        double i3 = 16.0 - INSET;
        // chords along Z
        shape = VoxelShapes.union(shape, Block.createCuboidShape(i0, i0, 0, i1, i1, 16));
        shape = VoxelShapes.union(shape, Block.createCuboidShape(i2, i0, 0, i3, i1, 16));
        shape = VoxelShapes.union(shape, Block.createCuboidShape(i0, i2, 0, i1, i3, 16));
        shape = VoxelShapes.union(shape, Block.createCuboidShape(i2, i2, 0, i3, i3, 16));
        return shape;
    }

    private static VoxelShape buildEwCollision() {
        VoxelShape shape = VoxelShapes.empty();
        double i0 = INSET;
        double i1 = INSET + CHORD;
        double i2 = 16.0 - INSET - CHORD;
        double i3 = 16.0 - INSET;
        shape = VoxelShapes.union(shape, Block.createCuboidShape(0, i0, i0, 16, i1, i1));
        shape = VoxelShapes.union(shape, Block.createCuboidShape(0, i0, i2, 16, i1, i3));
        shape = VoxelShapes.union(shape, Block.createCuboidShape(0, i2, i0, 16, i3, i1));
        shape = VoxelShapes.union(shape, Block.createCuboidShape(0, i2, i2, 16, i3, i3));
        return shape;
    }

    @Override
    protected void appendProperties(StateManager.Builder<Block, BlockState> builder) {
        builder.add(SHAPE, UP, DOWN, HANG);
    }

    @Nullable
    @Override
    public BlockState getPlacementState(ItemPlacementContext ctx) {
        World world = ctx.getWorld();
        BlockPos pos = ctx.getBlockPos();
        return withConnections(getDefaultState(),world,pos);
    }

    @Override
    protected BlockState getStateForNeighborUpdate(
            BlockState state,
            WorldView world,
            net.minecraft.world.tick.ScheduledTickView tickView,
            BlockPos pos,
            Direction direction,
            BlockPos neighborPos,
            BlockState neighborState,
            net.minecraft.util.math.random.Random random) {
        return withConnections(state, world, pos);
    }

    @Override
    public void onBlockAdded(BlockState state, World world, BlockPos pos, BlockState oldState, boolean notify) {
        super.onBlockAdded(state, world, pos, oldState, notify);
        if (!world.isClient && !oldState.isOf(this)) {
            BlockState updated = withConnections(state, world, pos);
            if (updated != state) {
                world.setBlockState(pos, updated, Block.NOTIFY_LISTENERS);
            }
            if (world.getBlockState(pos.down()).getBlock() instanceof LineArraySpeakerBlock) {
                LineArraySpeakerBlock.refreshColumnLayers(world, pos.down());
            }
        }
    }

    @Override
    protected VoxelShape getOutlineShape(BlockState state, BlockView world, BlockPos pos, ShapeContext context) {
        return OUTLINE;
    }

    @Override
    protected VoxelShape getCollisionShape(BlockState state, BlockView world, BlockPos pos, ShapeContext context) {
        VoxelShape shape=COLLISIONS[state.get(SHAPE).ordinal()];
        return state.get(UP) || state.get(DOWN) ? VoxelShapes.union(shape,COLLISION_VERTICAL) : shape;
    }

    private BlockState withConnections(BlockState state, WorldView world, BlockPos pos) {
        boolean n = isScaffold(world, pos.north());
        boolean s = isScaffold(world, pos.south());
        boolean e = isScaffold(world, pos.east());
        boolean w = isScaffold(world, pos.west());
        boolean u = isScaffold(world, pos.up());
        boolean d = isScaffold(world, pos.down());
        boolean hang = isHangableBelow(world, pos.down());

        ScaffoldShape shape = ScaffoldShape.resolve(n, s, e, w, u, d);
        return state
                .with(SHAPE, shape)
                .with(UP, u)
                .with(DOWN, d)
                .with(HANG, hang);
    }

    /** Recompute connection flags at {@code pos} if it holds a scaffold. */
    public static void refreshConnections(World world, BlockPos pos) {
        if (world == null || world.isClient() || pos == null) {
            return;
        }
        BlockState state = world.getBlockState(pos);
        if (!(state.getBlock() instanceof ScaffoldBlock block)) {
            return;
        }
        BlockState updated = block.withConnections(state, world, pos);
        if (updated != state) {
            world.setBlockState(pos, updated, Block.NOTIFY_LISTENERS);
        }
    }

    private static boolean isScaffold(WorldView world, BlockPos pos) {
        return world.getBlockState(pos).getBlock() instanceof ScaffoldBlock;
    }

    private static boolean isHangableBelow(WorldView world, BlockPos pos) {
        Block block = world.getBlockState(pos).getBlock();
        return isHangableSpeaker(block) || block instanceof StageLampBlock;
    }

    public static boolean isHangableSpeaker(Block block) {
        return block == ModBlocks.LINE_ARRAY_SPEAKER_BLOCK
                || block == ModBlocks.SURROUND_SPEAKER_BLOCK
                || block == ModBlocks.TWEETER_BLOCK;
    }
}
