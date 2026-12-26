package com.example.client.render.field;

import com.example.block.ModBlocks;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.resources.Identifier;
import com.example.block.ScaffoldBlock;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Physical display panels and trusses share the opaque pre-entity stage. */
public final class FieldInstallations {
    private FieldInstallations() {}

    // The default lightning layer writes depth even for invisible edges. Respect opaque
    // geometry without masking the projected spot, adjacent beams or the glass itself.
    static final RenderPipeline SHAFT = RenderPipelines.register(RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath("miningqwq","pipeline/stage_beam"))
            .withVertexShader("core/rendertype_lightning").withFragmentShader("core/rendertype_lightning")
            .withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR).withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false))
            .withColorTargetState(new ColorTargetState(BlendFunction.LIGHTNING)).build());
    static final RenderType BEAM = RenderType.create("miningqwq_stage_beam",
            RenderSetup.builder(SHAFT).createRenderSetup());
    private static final Map<ClientLevel, Map<Long,Section>> WORLDS = new WeakHashMap<>();

    private record Section(Set<BlockPos> positions, AABB bounds) {
        Section(BlockPos pos) {
            this(new HashSet<>(), new AABB(pos.getX() & ~15, pos.getY() & ~15, pos.getZ() & ~15,
                    (pos.getX() & ~15) + 16, (pos.getY() & ~15) + 16, (pos.getZ() & ~15) + 16));
        }
    }

    private static long sectionKey(BlockPos pos) { return SectionPos.asLong(pos); }

    private static void unload(ClientLevel world, LevelChunk chunk) {
        var sections = WORLDS.get(world);
        if (sections == null) return;
        for (int k = 0; k < chunk.getSections().length; k++)
            sections.remove(SectionPos.asLong(chunk.getPos().x(), chunk.getSectionYFromSectionIndex(k), chunk.getPos().z()));
    }

    static void register() {
        ClientChunkEvents.CHUNK_LOAD.register(FieldInstallations::index);
        ClientChunkEvents.CHUNK_UNLOAD.register(FieldInstallations::unload);
        LevelExtractionEvents.END_EXTRACTION.register(FieldInstallations::extract);
        LevelExtractionEvents.END_EXTRACTION.register(StageBeamPass::extract);
        LevelRenderEvents.COLLECT_SUBMITS.register(FieldInstallations::submit);
    }

    private static boolean supported(BlockState state) {
        return state.is(ModBlocks.SCAFFOLD_BLOCK) || state.is(ModBlocks.WEB_SCREEN_BLOCK);
    }

    private static void index(ClientLevel world, LevelChunk chunk) {
        var chunks = WORLDS.computeIfAbsent(world, ignored -> new HashMap<>());
        unload(world, chunk);
        var sections = chunk.getSections();
        for (int k = 0; k < sections.length; k++) {
            var section = sections[k];
            if (!section.maybeHas(FieldInstallations::supported)) continue;
            int bottom = chunk.getSectionYFromSectionIndex(k) << 4;
            for (int y=0;y<16;y++) for (int z=0;z<16;z++) for (int x=0;x<16;x++) {
                if (supported(section.getBlockState(x,y,z))) {
                    var pos = new BlockPos(chunk.getPos().getMinBlockX()+x, bottom+y, chunk.getPos().getMinBlockZ()+z);
                    chunks.computeIfAbsent(sectionKey(pos), ignored -> new Section(pos)).positions.add(pos);
                }
            }
        }
    }

    public static void changed(ClientLevel world, BlockPos pos, BlockState before, BlockState after) {
        if (supported(before) == supported(after)) return;
        var chunks = WORLDS.computeIfAbsent(world, ignored -> new HashMap<>());
        long key = sectionKey(pos);
        if (supported(after)) chunks.computeIfAbsent(key, ignored -> new Section(pos)).positions.add(pos.immutable());
        else {
            var section = chunks.get(key);
            if (section != null && section.positions.remove(pos) && section.positions.isEmpty()) chunks.remove(key);
        }
    }

    static String truss(BlockState state) {
        String shape = state.getValue(ScaffoldBlock.SHAPE).getSerializedName();
        if (shape.equals("vertical")) {
            boolean up = state.getValue(ScaffoldBlock.UP), down = state.getValue(ScaffoldBlock.DOWN);
            if (up && down) shape += "_mid";
            else if (up) shape += "_top";
            else if (down) shape += "_bot";
        }
        return "block/scaffold_" + shape;
    }

    private record Installation(BlockPos pos, Direction facing, String mesh, boolean hang, FieldRenderers.Lighting lighting) {}
    private static final RenderStateDataKey<List<Installation>> VISIBLE = RenderStateDataKey.create();

    private static void extract(LevelExtractionContext context) {
        var world = context.level();
        var chunks = WORLDS.get(world);
        if (chunks == null || chunks.isEmpty()) {
            if (context.levelState().getData(VISIBLE) != null) context.levelState().setData(VISIBLE, List.of());
            return;
        }
        var visible = new ArrayList<Installation>();
        var frustum = context.camera().getCullFrustum();
        for (var section : chunks.values()) {
            if (frustum != null && !frustum.isVisible(section.bounds)) continue;
            var loaded=com.example.util.LoadedWorldAccess.getChunk(world,
                    (int)section.bounds.minX>>4,(int)section.bounds.minZ>>4);
            if (loaded==null) continue;
            for (var pos : section.positions) {
                if (frustum != null && !frustum.isVisible(new AABB(pos))) continue;
                var state = loaded.getBlockState(pos);
                if (!supported(state)) continue;
                boolean screen = state.is(ModBlocks.WEB_SCREEN_BLOCK);
                var facing = screen ? state.getValue(BlockStateProperties.HORIZONTAL_FACING) : Direction.NORTH;
                var light = FieldRenderers.Lighting.sample(world, pos, facing, LightCoordsUtil.getLightCoords(world, pos));
                visible.add(new Installation(pos, facing, screen ? "block/web_screen" : truss(state),
                        !screen && state.getValue(ScaffoldBlock.HANG), light));
            }
        }
        context.levelState().setData(VISIBLE, visible);
    }

    private static void submit(LevelRenderContext context) {
        var camera = context.levelState().cameraRenderState;
        var matrices = context.poseStack();
        for (var piece : context.levelState().getDataOrDefault(VISIBLE, List.of())) {
            var p = piece.pos;
            matrices.pushPose();
            matrices.translate(p.getX()-camera.pos.x, p.getY()-camera.pos.y, p.getZ()-camera.pos.z);
            FieldRenderers.face(matrices, piece.facing);
            var light = piece.lighting;
            FieldMesh.INSTANCE.submit(piece.mesh, matrices, context.submitNodeCollector(), light.diffuse(), light.illumination(), light.direct(), camera);
            if (piece.hang) FieldMesh.INSTANCE.submit("block/scaffold_hang", matrices, context.submitNodeCollector(),
                    light.diffuse(), light.illumination(), light.direct(), camera);
            matrices.popPose();
        }
    }
}
