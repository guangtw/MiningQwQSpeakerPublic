package com.example.block;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ShapeContext;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.state.StateManager;
import net.minecraft.state.property.BooleanProperty;
import net.minecraft.state.property.EnumProperty;
import net.minecraft.state.property.Properties;
import net.minecraft.util.ActionResult;
import net.minecraft.util.BlockMirror;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.random.Random;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.BlockView;
import net.minecraft.world.World;
import net.minecraft.world.WorldView;
import net.minecraft.world.tick.ScheduledTickView;

public final class StageLampBlock extends Block implements net.minecraft.block.BlockEntityProvider {
    @Override
    public StageLampEntity createBlockEntity(BlockPos pos, BlockState state) {
        return new StageLampEntity(pos, state);
    }

    public static final net.minecraft.state.property.IntProperty LEVEL =
            net.minecraft.state.property.IntProperty.of("intensity", 0, 15);
    public static final EnumProperty<Direction> FACING = Properties.HORIZONTAL_FACING;
    public static final EnumProperty<Direction> MOUNT = EnumProperty.of("mount", Direction.class);
    public static final BooleanProperty LIT = Properties.LIT;
    private static final VoxelShape BODY = Block.createCuboidShape(.6, 0, .15, 15.4, 15, 14.7);
    private static final VoxelShape SIDE = Block.createCuboidShape(.15, 0, .6, 14.7, 15, 15.4);
    private static final VoxelShape CLAMP = Block.createCuboidShape(5, 14, 5, 11, 16, 11);
    private static final VoxelShape NS = net.minecraft.util.shape.VoxelShapes.union(BODY, CLAMP);
    private static final VoxelShape EW = net.minecraft.util.shape.VoxelShapes.union(SIDE, CLAMP);

    public StageLampBlock(Settings settings) {
        super(settings);
        setDefaultState(getDefaultState().with(FACING, Direction.NORTH).with(MOUNT,Direction.UP).with(LIT, false).with(LEVEL, 15));
    }

    @Override
    protected void appendProperties(StateManager.Builder<Block, BlockState> builder) {
        builder.add(FACING, LIT, LEVEL, MOUNT);
    }

    @Override
    public BlockState getPlacementState(ItemPlacementContext ctx) {
        Direction side=ctx.getSide();
        Direction facing=side.getAxis().isHorizontal() ? side : ctx.getHorizontalPlayerFacing().getOpposite();
        var state=getDefaultState().with(FACING,facing).with(MOUNT,side.getOpposite());
        var custom=ctx.getStack().get(net.minecraft.component.DataComponentTypes.CUSTOM_DATA);
        if (custom!=null && custom.copyNbt().contains("Program")) {
            var cue=LightCue.unpack(custom.copyNbt().getLong("Program"),0);
            state=state.with(LEVEL,(cue.level()*15+99)/100);
        }
        return state;
    }

    @Override public void onPlaced(World world, BlockPos pos, BlockState state,
            net.minecraft.entity.LivingEntity placer, net.minecraft.item.ItemStack stack) {
        super.onPlaced(world,pos,state,placer,stack);
        var custom=stack.get(net.minecraft.component.DataComponentTypes.CUSTOM_DATA);
        if (!world.isClient() && custom!=null && com.example.util.LoadedWorldAccess.getBlockEntity(world,pos) instanceof StageLampEntity lamp) {
            var data=custom.copyNbt();
            if (data.contains("Program")) {
                lamp.restore(LightCue.unpack(data.getLong("Program"),data.getInt("Sequence")).withShow(data.getLong("Show")).blackout(false,false),
                        data.getInt("SavedSteps"),data.getInt("Pitch"));
            }
        }
    }

    @Override
    protected boolean canPlaceAt(BlockState state, WorldView world, BlockPos pos) {
        Direction mount=state.get(MOUNT);
        BlockPos above = pos.offset(mount);
        BlockState support = world.getBlockState(above);
        return support.getBlock() instanceof ScaffoldBlock || support.isSideSolidFullSquare(world, above, mount.getOpposite());
    }

    @Override
    protected BlockState getStateForNeighborUpdate(BlockState state, WorldView world, ScheduledTickView ticks,
            BlockPos pos, Direction side, BlockPos neighborPos, BlockState neighbor, Random random) {
        return side == state.get(MOUNT) && !canPlaceAt(state, world, pos) ? Blocks.AIR.getDefaultState() : state;
    }

    @Override
    protected ActionResult onUse(BlockState state, World world, BlockPos pos, PlayerEntity player, BlockHitResult hit) {
        if (!player.getAbilities().allowModifyWorld) return ActionResult.PASS;
        if (!world.isClient()) {
            BlockState updated = player.isSneaking() ? rotate(state, BlockRotation.CLOCKWISE_90) : state.cycle(LIT);
            if (world.setBlockState(pos, updated, Block.NOTIFY_ALL)
                    && com.example.util.LoadedWorldAccess.getBlockEntity(world,pos) instanceof StageLampEntity lamp) {
                var edit=player.isSneaking() ? LightCue.Edit.ROTATE : updated.get(LIT) ? LightCue.Edit.ON : LightCue.Edit.OFF;
                lamp.apply(lamp.edit(edit,0),lamp.source());
            }
        }
        return ActionResult.SUCCESS;
    }

    @Override
    protected BlockState rotate(BlockState state, BlockRotation rotation) {
        return state.with(FACING, rotation.rotate(state.get(FACING)));
    }

    @Override
    protected BlockState mirror(BlockState state, BlockMirror mirror) {
        return rotate(state, mirror.getRotation(state.get(FACING)));
    }

    @Override
    protected VoxelShape getOutlineShape(BlockState state, BlockView world, BlockPos pos, ShapeContext context) {
        return state.get(FACING).getAxis() == Direction.Axis.Z ? NS : EW;
    }
}
