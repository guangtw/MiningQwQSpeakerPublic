package com.example.block;

import com.example.util.LoadedWorldAccess;
import com.example.MiningQwQMod;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 屏幕集群：自动成簇（放置/破坏后重建）。
 * <p>
 * 集群 = 同朝向、共面的连通 WebScreen 集合（<b>不要求填满矩形</b>）。
 * 以连通分量的轴对齐包围盒最大宽×高作为虚拟画布；缺角/圆形布局均可。
 * origin 取包围盒中存在的最靠「左下」成员，仅 origin 持有 URL / MCEF。
 * 渲染侧对 16:9 内容做 cover 裁切铺满包围盒。
 */
public final class ScreenClusterRegistry {

    /**
     * 单簇最大边长（格）。圆形/环形巨幕（如 33 直径圆环）包围盒可达 33×33，
     * 旧值 16 会让大圆环直接组簇失败、退化为全部 1×1 独立屏；64 留足余量。
     * 唯一的权威常量：WebScreenBlockEntity 引用此处。
     */
    public static final int MAX_CLUSTER_SPAN = 64;

    // World identity (including client/server and reconnects), immutable positions only.
    private static final Map<World, Set<BlockPos>> LOADED = new java.util.WeakHashMap<>();

    static synchronized void track(World world, BlockPos pos, boolean present) {
        if (world == null) return;
        if (present) LOADED.computeIfAbsent(world, k -> new HashSet<>()).add(pos.toImmutable());
        else {
            Set<BlockPos> bucket = LOADED.get(world);
            if (bucket != null) bucket.remove(pos);
        }
    }

    static synchronized List<BlockPos> loaded(World world) {
        return List.copyOf(LOADED.getOrDefault(world, Set.of()));
    }

    private ScreenClusterRegistry() {
    }

    /**
     * 方块被破坏：散簇相关成员，并对幸存者自动重建。
     */
    public static void onWebScreenRemoved(WebScreenBlockEntity removed) {
        if (removed == null) {
            return;
        }
        World world = removed.getWorld();
        if (!(world instanceof ServerWorld serverWorld)) {
            return;
        }

        var oldOrigin = LoadedWorldAccess.getBlockEntity(serverWorld, removed.getClusterOrigin(), WebScreenBlockEntity.class);
        String url = oldOrigin == null ? removed.getUrl() : oldOrigin.getUrl();
        Set<BlockPos> survivors = dissolveClusterMembers(serverWorld, removed);
        survivors.remove(removed.getPos());
        rebuildClustersFromSeeds(serverWorld, survivors, null, removed.getPos());
        if (url != null && !url.isEmpty()) {
            for (var pos : survivors) {
                var be = LoadedWorldAccess.getBlockEntity(serverWorld, pos, WebScreenBlockEntity.class);
                if (be != null && !be.isRemoved() && be.isClusterOrigin() && be.getUrl().isEmpty())
                    be.setUrlAndSync(url);
            }
        }
    }

    public static int tryAutoClusterFrom(ServerWorld world, BlockPos anchorPos, PlayerEntity notifyPlayer) {
        return rebuildClustersFrom(world, anchorPos, notifyPlayer);
    }

    /**
     * 从种子出发：先吸收连通分量上的旧簇，再按实际异形成员重建。
     */
    public static int rebuildClustersFrom(ServerWorld world, BlockPos seedPos, PlayerEntity notifyPlayer) {
        return seedPos == null ? 0 : rebuildClustersFromSeeds(world, Set.of(seedPos), notifyPlayer);
    }

    /**
     * 批量重建若干种子。处于同一连通片的种子只处理一次，洞和缺角不会被补齐。
     */
    public static int rebuildClustersFromSeeds(ServerWorld world, Set<BlockPos> seedPositions,
            PlayerEntity notifyPlayer) {
        return rebuildClustersFromSeeds(world, seedPositions, notifyPlayer, null);
    }

    private static int rebuildClustersFromSeeds(ServerWorld world, Set<BlockPos> seedPositions,
            PlayerEntity notifyPlayer, BlockPos excluded) {
        if (world == null || seedPositions == null || seedPositions.isEmpty()) {
            return 0;
        }

        List<BlockPos> orderedSeeds = seedPositions.stream()
                .filter(pos -> pos != null)
                .map(BlockPos::toImmutable)
                .sorted(Comparator.comparingInt(BlockPos::getY)
                        .thenComparingInt(BlockPos::getX)
                        .thenComparingInt(BlockPos::getZ))
                .toList();
        Set<BlockPos> processed = new HashSet<>();
        int totalFormed = 0;

        for (BlockPos seedPos : orderedSeeds) {
            if (processed.contains(seedPos)) {
                continue;
            }
            if (!(LoadedWorldAccess.getBlockEntity(world, seedPos) instanceof WebScreenBlockEntity seed)) {
                processed.add(seedPos);
                continue;
            }
            Direction facing = seed.getCachedState().contains(WebScreenBlock.FACING)
                    ? seed.getCachedState().get(WebScreenBlock.FACING)
                    : null;
            Integer fixedPlane = facing != null ? getFixedPlane(seedPos, facing) : null;
            if (facing == null || facing.getAxis().isVertical() || fixedPlane == null) {
                processed.add(seedPos);
                continue;
            }

            Set<BlockPos> connected = collectConnected(world, seedPos, facing, fixedPlane, excluded);
            Set<BlockPos> workset = new HashSet<>(connected);
            for (BlockPos pos : new ArrayList<>(connected)) {
                if (LoadedWorldAccess.getBlockEntity(world, pos) instanceof WebScreenBlockEntity member
                        && (member.getClusterW() > 1 || member.getClusterH() > 1)) {
                    workset.addAll(dissolveClusterMembers(world, member));
                }
            }

            Set<BlockPos> candidates = new HashSet<>();
            for (BlockPos pos : workset) {
                if (isCandidateScreen(world, pos, facing, fixedPlane, excluded)) {
                    candidates.add(pos.toImmutable());
                }
            }
            processed.addAll(candidates);
            if (candidates.isEmpty()) {
                continue;
            }

            Map<ScreenShapePlanner.Cell, BlockPos> positionsByCell = new LinkedHashMap<>();
            for (BlockPos pos : candidates) {
                if (LoadedWorldAccess.getBlockEntity(world, pos) instanceof WebScreenBlockEntity member) {
                    member.applyClusterLayout(null, 0, 0, 1, 1, null);
                    positionsByCell.put(new ScreenShapePlanner.Cell(getHorizontalAxisValue(pos, facing), pos.getY()),
                            pos);
                }
            }

            for (Set<ScreenShapePlanner.Cell> planned : ScreenShapePlanner.partition(
                    positionsByCell.keySet(), MAX_CLUSTER_SPAN)) {
                Set<BlockPos> members = new HashSet<>();
                for (ScreenShapePlanner.Cell cell : planned) {
                    BlockPos pos = positionsByCell.get(cell);
                    if (pos != null) {
                        members.add(pos);
                    }
                }
                int formed = formClusterFromMembers(world, members, facing);
                totalFormed += formed;
                if (formed > 1) {
                    announceCluster(world, members.iterator().next(), facing, formed, notifyPlayer);
                }
            }
        }
        return totalFormed;
    }

    private static void announceCluster(ServerWorld world, BlockPos memberPos, Direction facing, int formed,
            PlayerEntity notifyPlayer) {
        if (!(LoadedWorldAccess.getBlockEntity(world, memberPos) instanceof WebScreenBlockEntity member)) {
            return;
        }
        int width = member.getClusterW();
        int height = member.getClusterH();
        BlockPos origin = member.getClusterOrigin();
        MiningQwQMod.LOGGER.info("[WebScreen] auto-cluster bbox {}x{} members={} at {} facing={}",
                width, height, formed, origin, facing);
        if (notifyPlayer != null) {
            notifyPlayer.sendMessage(
                    Text.literal("[屏幕] 已组成 " + width + "×" + height + " 异形画布（" + formed + " 块，可缺角）")
                            .formatted(Formatting.GREEN),
                    true);
        } else {
            notifyNearby(world, origin, width, height, formed);
        }
    }

    /**
     * 由连通成员集合成簇：包围盒 maxW×maxH，不要求矩形填满。
     */
    public static int formClusterFromMembers(ServerWorld world, Set<BlockPos> members, Direction facing) {
        if (world == null || members == null || members.isEmpty() || facing == null) {
            return 0;
        }
        if (facing.getAxis().isVertical()) {
            return 0;
        }

        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        int minHoriz = Integer.MAX_VALUE;
        int maxHoriz = Integer.MIN_VALUE;
        for (BlockPos p : members) {
            minY = Math.min(minY, p.getY());
            maxY = Math.max(maxY, p.getY());
            int horiz = getHorizontalAxisValue(p, facing);
            minHoriz = Math.min(minHoriz, horiz);
            maxHoriz = Math.max(maxHoriz, horiz);
        }

        int width = maxHoriz - minHoriz + 1;
        int height = maxY - minY + 1;
        if (width <= 0 || height <= 0 || width > MAX_CLUSTER_SPAN || height > MAX_CLUSTER_SPAN) {
            return members.size() == 1 ? 1 : 0;
        }

        // 单块
        if (members.size() == 1) {
            BlockPos only = members.iterator().next();
            if (LoadedWorldAccess.getBlockEntity(world, only) instanceof WebScreenBlockEntity be) {
                be.applyClusterLayout(null, 0, 0, 1, 1, null);
            }
            return 1;
        }

        // cell 坐标：相对包围盒「左下」；origin 取存在的最左下成员
        String originUrl = "";

        record Cell(BlockPos pos, int cellX, int cellY) {
        }
        List<Cell> cells = new ArrayList<>();
        for (BlockPos p : members) {
            int cellX = horizontalToCellX(p, facing, minHoriz, maxHoriz);
            int cellY = p.getY() - minY;
            cells.add(new Cell(p.toImmutable(), cellX, cellY));
        }

        cells.sort((a, b) -> {
            int c = Integer.compare(a.cellY, b.cellY);
            if (c != 0) {
                return c;
            }
            return Integer.compare(a.cellX, b.cellX);
        });
        Cell originCell = cells.get(0);
        BlockPos originPos = originCell.pos;

        if (LoadedWorldAccess.getBlockEntity(world, originPos) instanceof WebScreenBlockEntity originBe
                && originBe.getUrl() != null && !originBe.getUrl().isEmpty()) {
            originUrl = originBe.getUrl();
        } else {
            for (Cell c : cells) {
                if (LoadedWorldAccess.getBlockEntity(world, c.pos) instanceof WebScreenBlockEntity be
                        && be.getUrl() != null && !be.getUrl().isEmpty()) {
                    originUrl = be.getUrl();
                    break;
                }
            }
        }

        int count = 0;
        for (Cell c : cells) {
            if (LoadedWorldAccess.getBlockEntity(world, c.pos) instanceof WebScreenBlockEntity member) {
                member.applyClusterLayout(originPos, c.cellX, c.cellY, width, height, facing);
                if (c.pos.equals(originPos)) {
                    if (!originUrl.isEmpty()) {
                        member.setUrlAndSync(originUrl);
                    }
                    if (width > 1 || height > 1) {
                        member.setDisplayMode(com.example.screen.ScreenDisplayMode.CINEMA);
                    }
                } else {
                    member.setUrlAndSync("");
                }
                count++;
            }
        }
        return count;
    }

    /**
     * 水平轴 → cellX：与 {@link #computeMemberPos} 一致。
     * NORTH：cellX 增大时 X 减小；SOUTH：X 增大；EAST：Z 减小；WEST：Z 增大。
     */
    private static int horizontalToCellX(BlockPos p, Direction facing, int minHoriz, int maxHoriz) {
        int horiz = getHorizontalAxisValue(p, facing);
        return switch (facing) {
            case NORTH -> maxHoriz - horiz;
            case SOUTH -> horiz - minHoriz;
            case EAST -> maxHoriz - horiz;
            case WEST -> horiz - minHoriz;
            default -> horiz - minHoriz;
        };
    }

    private static void notifyNearby(ServerWorld world, BlockPos origin, int w, int h, int count) {
        if (world.getServer() == null) {
            return;
        }
        Text msg = Text.literal("[屏幕] 已自动组成 " + w + "×" + h + " 巨幕（" + count + " 块）")
                .formatted(Formatting.GREEN);
        for (ServerPlayerEntity player : world.getServer().getPlayerManager().getPlayerList()) {
            if (player.getWorld() != world) {
                continue;
            }
            if (player.squaredDistanceTo(origin.getX() + 0.5, origin.getY() + 0.5, origin.getZ() + 0.5) <= 48 * 48) {
                player.sendMessage(msg, true);
            }
        }
    }

    /**
     * 将某成员所在簇全部重置为 1×1，返回成员位置集合（含自己）。
     */
    private static Set<BlockPos> dissolveClusterMembers(ServerWorld world, WebScreenBlockEntity anyMember) {
        Set<BlockPos> members = new HashSet<>();
        if (anyMember == null) {
            return members;
        }
        BlockPos originPos = anyMember.getClusterOrigin();
        int w = Math.max(1, anyMember.getClusterW());
        int h = Math.max(1, anyMember.getClusterH());
        Direction facing = anyMember.getClusterFacing();
        if (facing == null || facing.getAxis().isVertical()) {
            members.add(anyMember.getPos().toImmutable());
            anyMember.applyClusterLayout(null, 0, 0, 1, 1, null);
            return members;
        }

        BlockPos canvasBase = computeCanvasBase(
                anyMember.getPos(), facing, anyMember.getCellX(), anyMember.getCellY());
        for (int dx = 0; dx < w; dx++) {
            for (int dy = 0; dy < h; dy++) {
                BlockPos memberPos = computeMemberPos(canvasBase, facing, dx, dy);
                if (!world.isChunkLoaded(memberPos.getX() >> 4, memberPos.getZ() >> 4)) {
                    continue;
                }
                if (LoadedWorldAccess.getBlockEntity(world, memberPos) instanceof WebScreenBlockEntity peer
                        && peer.getClusterOrigin().equals(originPos)
                        && peer.getClusterW() == w
                        && peer.getClusterH() == h
                        && peer.getClusterFacing() == facing) {
                    members.add(memberPos.toImmutable());
                    peer.applyClusterLayout(null, 0, 0, 1, 1, null);
                }
            }
        }
        return members;
    }

    private static Set<BlockPos> collectConnected(ServerWorld world, BlockPos anchorPos, Direction facing,
            int fixedPlane, BlockPos excluded) {
        Set<BlockPos> connected = new HashSet<>();
        Deque<BlockPos> queue = new ArrayDeque<>();
        connected.add(anchorPos.toImmutable());
        queue.add(anchorPos.toImmutable());

        while (!queue.isEmpty() && connected.size() <= MAX_CLUSTER_SPAN * MAX_CLUSTER_SPAN) {
            BlockPos current = queue.pollFirst();
            for (Direction step : getPlaneSearchSteps(facing)) {
                BlockPos next = current.offset(step);
                if (connected.contains(next)) {
                    continue;
                }
                if (!isCandidateScreen(world, next, facing, fixedPlane, excluded)) {
                    continue;
                }
                BlockPos imm = next.toImmutable();
                connected.add(imm);
                queue.add(imm);
            }
        }
        return connected;
    }

    private static Direction[] getPlaneSearchSteps(Direction facing) {
        if (facing == Direction.NORTH || facing == Direction.SOUTH) {
            return new Direction[] { Direction.UP, Direction.DOWN, Direction.EAST, Direction.WEST };
        }
        if (facing == Direction.EAST || facing == Direction.WEST) {
            return new Direction[] { Direction.UP, Direction.DOWN, Direction.NORTH, Direction.SOUTH };
        }
        return new Direction[0];
    }

    private static boolean isCandidateScreen(ServerWorld world, BlockPos pos, Direction facing, int fixedPlane, BlockPos excluded) {
        if (pos.equals(excluded)) return false;
        var chunk = LoadedWorldAccess.getChunk(world, pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null || !chunk.getBlockState(pos).isOf(ModBlocks.WEB_SCREEN_BLOCK)) return false;
        if (getFixedPlane(pos, facing) == null || getFixedPlane(pos, facing) != fixedPlane) {
            return false;
        }
        if (!(LoadedWorldAccess.getBlockEntity(world, pos) instanceof WebScreenBlockEntity be)) {
            return false;
        }
        if (be.isRemoved()) return false;
        Direction memberFacing = be.getCachedState().contains(WebScreenBlock.FACING)
                ? be.getCachedState().get(WebScreenBlock.FACING)
                : null;
        return memberFacing == facing;
    }

    private static Integer getFixedPlane(BlockPos pos, Direction facing) {
        if (facing == Direction.NORTH || facing == Direction.SOUTH) {
            return pos.getZ();
        }
        if (facing == Direction.EAST || facing == Direction.WEST) {
            return pos.getX();
        }
        return null;
    }

    private static int getHorizontalAxisValue(BlockPos pos, Direction facing) {
        return (facing == Direction.NORTH || facing == Direction.SOUTH) ? pos.getX() : pos.getZ();
    }

    public static BlockPos computeCanvasBase(BlockPos actualMember, Direction facing, int cellX, int cellY) {
        return computeMemberPos(actualMember, facing, -cellX, -cellY);
    }

    public static int computeCellXFromOffset(Direction facing, int originCellX, int blockDx, int blockDz) {
        return switch (facing) {
            case NORTH -> originCellX - blockDx;
            case SOUTH -> originCellX + blockDx;
            case EAST -> originCellX - blockDz;
            case WEST -> originCellX + blockDz;
            default -> originCellX + blockDx;
        };
    }

    public static BlockPos computeMemberPos(BlockPos origin, Direction facing, int cellX, int cellY) {
        switch (facing) {
            case NORTH -> {
                return new BlockPos(origin.getX() - cellX, origin.getY() + cellY, origin.getZ());
            }
            case SOUTH -> {
                return new BlockPos(origin.getX() + cellX, origin.getY() + cellY, origin.getZ());
            }
            case EAST -> {
                return new BlockPos(origin.getX(), origin.getY() + cellY, origin.getZ() - cellX);
            }
            case WEST -> {
                return new BlockPos(origin.getX(), origin.getY() + cellY, origin.getZ() + cellX);
            }
            default -> {
                return origin;
            }
        }
    }
}
