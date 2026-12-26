package com.example.block;

import net.minecraft.block.Block;
import net.minecraft.block.BlockEntityProvider;
import net.minecraft.block.BlockState;
import net.minecraft.block.ShapeContext;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.state.StateManager;
import net.minecraft.state.property.EnumProperty;
import net.minecraft.state.property.Properties;
import net.minecraft.util.BlockMirror;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.util.shape.VoxelShapes;
import net.minecraft.world.BlockView;

/** A directional front panel, with precomputed outlines for the body and its taller fittings. */
final class MicUnit extends Block implements BlockEntityProvider {
    private static final EnumProperty<Direction> FACING = Properties.HORIZONTAL_FACING;
    private final VoxelShape[] shapes = new VoxelShape[Direction.values().length];

    MicUnit(Settings settings, int kind) {
        super(settings);
        setDefaultState(getStateManager().getDefaultState().with(FACING, Direction.NORTH));
        for (var facing : Direction.Type.HORIZONTAL) {
            shapes[facing.ordinal()] = switch (kind) {
                case 0 -> VoxelShapes.union(Block.createCuboidShape(4, 0, 4, 12, 1.44, 12),
                        Block.createCuboidShape(7, 1.44, 7, 9, 21, 9),
                        HorizontalFacingShapes.cuboidFacingNorth(6.8, 19.5, 1.4, 9.2, 25.2, 12, facing));
                case 1 -> VoxelShapes.union(
                        HorizontalFacingShapes.cuboidFacingNorth(.5, 0, 2.3, 15.5, 3.6, 12.9, facing),
                        HorizontalFacingShapes.cuboidFacingNorth(.4, 3.6, 10.9, 3, 11.9, 11.8, facing),
                        HorizontalFacingShapes.cuboidFacingNorth(13, 3.6, 10.9, 15.6, 11.9, 11.8, facing));
                default -> HorizontalFacingShapes.cuboidFacingNorth(.6, 0, 1.15, 15.4, 4.1, 15.12, facing);
            };
        }
    }

    @Override
    public MicUnitEntity createBlockEntity(BlockPos pos, BlockState state) {
        return new MicUnitEntity(pos, state);
    }

    @Override
    protected void appendProperties(StateManager.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Override
    public BlockState getPlacementState(ItemPlacementContext ctx) {
        return getDefaultState().with(FACING, ctx.getHorizontalPlayerFacing().getOpposite());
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
    protected VoxelShape getOutlineShape(BlockState state, BlockView world, BlockPos pos, ShapeContext ctx) {
        return shapes[state.get(FACING).ordinal()];
    }
}
