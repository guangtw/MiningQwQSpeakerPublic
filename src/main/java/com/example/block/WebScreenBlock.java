package com.example.block;

import com.example.util.LoadedWorldAccess;
import com.example.block.WebScreenBlockEntity.InteractionKind;
import net.minecraft.block.Block;
import net.minecraft.block.BlockEntityProvider;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.item.ItemStack;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.state.StateManager;
import net.minecraft.state.property.EnumProperty;
import net.minecraft.state.property.Properties;
import net.minecraft.util.ActionResult;
import net.minecraft.util.BlockMirror;
import net.minecraft.util.BlockRotation;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;
import org.jetbrains.annotations.Nullable;

public class WebScreenBlock extends Block implements BlockEntityProvider {
    public static final EnumProperty<Direction> FACING = Properties.HORIZONTAL_FACING;

    public WebScreenBlock(Settings settings) {
        super(settings);
        setDefaultState(getStateManager().getDefaultState().with(FACING, Direction.NORTH));
    }

    @Override
    protected void appendProperties(StateManager.Builder<Block, BlockState> builder) {
        builder.add(FACING);
    }

    @Nullable
    @Override
    public BlockState getPlacementState(ItemPlacementContext ctx) {
        // FACING = 画面朝向：朝向放置者（玩家面朝北时屏幕朝南对着玩家）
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
    public BlockEntity createBlockEntity(BlockPos pos, BlockState state) {
        return new WebScreenBlockEntity(pos, state);
    }

    @Override
    protected ActionResult onUse(BlockState state, World world, BlockPos pos, PlayerEntity player, BlockHitResult hit) {
        // 手持屏幕方块时优先允许原版放置逻辑，避免“必须按修饰键才能堆叠放置”。
        if (isHoldingWebScreenBlock(player)) {
            return ActionResult.PASS;
        }

        if (world.isClient()) {
            BlockEntity blockEntity = LoadedWorldAccess.getBlockEntity(world, pos);
            if (blockEntity instanceof WebScreenBlockEntity webScreenBlockEntity) {
                // 巨幕优先：默认右键打开简控面板；潜行 + 修饰键才映射网页交互。
                if (player != null && player.isSneaking()
                        && webScreenBlockEntity.resolveClientOriginEntity() != null
                        && webScreenBlockEntity.resolveClientOriginEntity().getDisplayMode().allowsInteraction()) {
                    InteractionKind kind;
                    try {
                        kind = com.example.client.ScreenClickModifierProbe.detect();
                    } catch (Throwable t) {
                        kind = InteractionKind.CLICK;
                    }
                    if (kind != InteractionKind.OPEN_CONFIG) {
                        webScreenBlockEntity.clientHandleUseHit(hit.getPos(), kind);
                        return ActionResult.SUCCESS;
                    }
                }
                com.example.client.WebScreenClientHooks.openConfigScreen(pos, webScreenBlockEntity.getUrl());
            }
        }

        return ActionResult.SUCCESS;
    }

    @Override
    protected void onBlockAdded(BlockState state, World world, BlockPos pos, BlockState oldState, boolean moved) {
        super.onBlockAdded(state, world, pos, oldState, moved);
        if (world instanceof ServerWorld server && !oldState.isOf(this) && server.getServer().isOnThread()) {
            WebScreenBatchCoordinator.added(server, pos);
        }
    }

    @Override
    public void onPlaced(World world, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack itemStack) {
        super.onPlaced(world, pos, state, placer, itemStack);
        if (!(world instanceof ServerWorld serverWorld)) {
            return;
        }
        PlayerEntity notify = placer instanceof PlayerEntity p ? p : null;
        if (!WebScreenBatchCoordinator.record(serverWorld, pos, notify)) {
            ScreenClusterRegistry.tryAutoClusterFrom(serverWorld, pos, notify);
        }
    }

    @Override
    protected void onStateReplaced(BlockState state, World world, BlockPos pos, BlockState newState, boolean moved) {
        // 必须在 super 移除 BE 之前处理：仅「真拆除」解散集群，退档卸载不会进这里。
        if (!state.isOf(newState.getBlock()) && !world.isClient()) {
            BlockEntity be = LoadedWorldAccess.getBlockEntity(world, pos);
            if (be instanceof WebScreenBlockEntity screen) {
                screen.onBlockBroken();
            }
        }
        super.onStateReplaced(state, world, pos, newState, moved);
    }

    private boolean isHoldingWebScreenBlock(PlayerEntity player) {
        return isWebScreenBlockItem(player.getMainHandStack()) || isWebScreenBlockItem(player.getOffHandStack());
    }

    private boolean isWebScreenBlockItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        if (!(stack.getItem() instanceof BlockItem blockItem)) {
            return false;
        }
        return blockItem.getBlock() == ModBlocks.WEB_SCREEN_BLOCK;
    }
}
