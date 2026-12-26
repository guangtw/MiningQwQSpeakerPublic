package com.example.client.render.field;

import com.example.block.ModBlocks;
import com.example.block.ScaffoldBlock;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.block.BlockState;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.RenderPhase;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.util.BufferAllocator;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.RotationAxis;
import net.minecraft.world.chunk.WorldChunk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Physical display panels and trusses share the opaque pre-entity stage. */
public final class FieldInstallations {
    private FieldInstallations() {}
    private static final Map<ClientWorld, Map<Long,Set<BlockPos>>> WORLDS = new WeakHashMap<>();

    private record Light(BlockPos pos, Direction facing, StageBeam beam) {}
    private static final ArrayList<Light> LIGHTS = new ArrayList<>();

    private record Lamp(String mesh, Matrix4f model, int light, float[] diffuse, int facing) {}
    private static final ArrayList<Lamp> LAMPS = new ArrayList<>();
    private static final Matrix4f VIEW = new Matrix4f();
    private static BufferAllocator overflow;

    static void release() {
        if (overflow != null) overflow.close();
        overflow = null;
        LAMPS.clear();
        LIGHTS.clear();
    }

    private static final class BeamLayer {
        // The volume can overlap the cabinets. Transparent edges must never occlude their geometry.
        static final RenderLayer INSTANCE = RenderLayer.of("miningqwq_stage_beam", VertexFormats.POSITION_COLOR,
                VertexFormat.DrawMode.QUADS, 65536, false, true, RenderLayer.MultiPhaseParameters.builder()
                        .program(RenderPhase.LIGHTNING_PROGRAM)
                        .transparency(RenderPhase.LIGHTNING_TRANSPARENCY)
                        .depthTest(RenderPhase.LEQUAL_DEPTH_TEST)
                        .writeMaskState(RenderPhase.COLOR_MASK)
                        .build(false));
    }

    static void register() {
        ClientChunkEvents.CHUNK_LOAD.register(FieldInstallations::index);
        ClientChunkEvents.CHUNK_UNLOAD.register((world,chunk) -> {
            var chunks = WORLDS.get(world);
            if (chunks != null) chunks.remove(chunk.getPos().toLong());
        });
        WorldRenderEvents.BEFORE_ENTITIES.register(FieldInstallations::render);
        WorldRenderEvents.AFTER_ENTITIES.register(FieldInstallations::drawBeams);
    }

    private static boolean supported(BlockState state) {
        return state.isOf(ModBlocks.STAGE_LAMP_BLOCK) || state.isOf(ModBlocks.SCAFFOLD_BLOCK) || state.isOf(ModBlocks.WEB_SCREEN_BLOCK);
    }

    private static void index(ClientWorld world, WorldChunk chunk) {
        var chunks = WORLDS.computeIfAbsent(world, ignored -> new HashMap<>());
        long key = chunk.getPos().toLong();
        chunks.remove(key);
        Set<BlockPos> positions = new HashSet<>();
        var sections = chunk.getSectionArray();
        for (int k = 0; k < sections.length; k++) {
            var section = sections[k];
            if (!section.hasAny(FieldInstallations::supported)) continue;
            int bottom = chunk.sectionIndexToCoord(k) << 4;
            for (int y=0;y<16;y++) for (int z=0;z<16;z++) for (int x=0;x<16;x++) {
                if (supported(section.getBlockState(x,y,z))) {
                    positions.add(new BlockPos(chunk.getPos().getStartX()+x,bottom+y,chunk.getPos().getStartZ()+z));
                }
            }
        }
        if (!positions.isEmpty()) chunks.put(key,positions);
    }

    public static void changed(ClientWorld world, BlockPos pos, BlockState before, BlockState after) {
        if (supported(before) == supported(after)) return;
        var chunks = WORLDS.computeIfAbsent(world, ignored -> new HashMap<>());
        long key = ChunkPos.toLong(pos);
        if (supported(after)) chunks.computeIfAbsent(key, ignored -> new HashSet<>()).add(pos.toImmutable());
        else {
            var positions = chunks.get(key);
            if (positions != null && positions.remove(pos) && positions.isEmpty()) chunks.remove(key);
        }
    }

    static String truss(BlockState state) {
        String shape = state.get(ScaffoldBlock.SHAPE).asString();
        if (shape.equals("vertical")) {
            boolean up = state.get(ScaffoldBlock.UP), down = state.get(ScaffoldBlock.DOWN);
            if (up && down) shape += "_mid";
            else if (up) shape += "_top";
            else if (down) shape += "_bot";
        }
        return "block/scaffold_" + shape;
    }

    private static void render(WorldRenderContext context) {
        LIGHTS.clear();
        LAMPS.clear();
        var world = context.world();
        var chunks = WORLDS.get(world);
        if (chunks == null || chunks.isEmpty() || context.consumers() == null) return;
        var eye = context.camera().getPos();
        VIEW.set(context.positionMatrix());
        boolean pack = WireCoverage.SHADER_PACK.getAsBoolean();
        MatrixStack matrices = new MatrixStack();
        for (var positions : chunks.values()) for (var pos : positions) {
            boolean body = context.frustum() == null || context.frustum().isVisible(new Box(pos));
            var loaded = com.example.util.LoadedWorldAccess.getChunk(world,pos.getX()>>4,pos.getZ()>>4);
            if (loaded==null) continue;
            var state = loaded.getBlockState(pos);
            if (!supported(state)) continue;
            boolean screen = state.isOf(ModBlocks.WEB_SCREEN_BLOCK);
            boolean lamp = state.isOf(ModBlocks.STAGE_LAMP_BLOCK);
            var facing = screen || lamp ? state.get(Properties.HORIZONTAL_FACING) : Direction.NORTH;
            var fixture=lamp && loaded.getBlockEntity(pos) instanceof com.example.block.StageLampEntity l ? l : null;
            boolean lit = lamp && (state.get(Properties.LIT) || fixture!=null && (fixture.white() || fixture.fading() || fixture.cue().aim()!=0));
            if (!body && (!lit || !context.frustum().isVisible(new Box(pos).expand(29)))) continue;
            int light = WorldRenderer.getLightmapCoordinates(world,pos);
            matrices.push();
            matrices.translate(pos.getX()-eye.x,pos.getY()-eye.y,pos.getZ()-eye.z);
            var mount=lamp ? state.get(com.example.block.StageLampBlock.MOUNT) : Direction.UP;
            if (body && lamp) {
                matrices.push();
                matrices.multiplyPositionMatrix(StageBeam.bracket(mount));
                String bracket="mount/"+StageBeam.mesh(pos,eye);
                var shade=FieldRenderers.diffuse(world,Direction.NORTH);
                if(pack) LAMPS.add(new Lamp(bracket,new Matrix4f(matrices.peek().getPositionMatrix()),light,shade,Direction.NORTH.ordinal()));
                else FieldMesh.INSTANCE.draw(bracket,matrices,context.consumers(),light,shade,Direction.NORTH.ordinal());
                matrices.pop();
            }
            FieldRenderers.face(matrices,facing);
            var beam = lit ? StageBeam.sample(world,pos,fixture,facing,eye,
                    FieldRenderers.focalPixels(),context.camera().getHorizontalPlane()) : null;
            pan(matrices, beam);
            if (body && fixture!=null) matrices.multiplyPositionMatrix(StageBeam.head(beam!=null ? beam.tiltDegrees() : mount==Direction.DOWN ? -fixture.pitch() : fixture.pitch()));
            float[] diffuse = FieldRenderers.diffuse(world,facing);
            if (body && lamp && pack) {
                LAMPS.add(new Lamp(StageBeam.mesh(pos,eye), new Matrix4f(matrices.peek().getPositionMatrix()),
                        light, diffuse, facing.ordinal()));
            } else if (body) FieldMesh.INSTANCE.draw(screen ? "block/web_screen" : lamp ? StageBeam.mesh(pos, eye) : truss(state),
                    matrices,context.consumers(),light,diffuse,lamp ? facing.ordinal() : -1);
            if (!screen && !lamp && state.get(ScaffoldBlock.HANG)) {
                FieldMesh.INSTANCE.draw("block/scaffold_hang",matrices,context.consumers(),light,diffuse);
            }
            if (beam != null) LIGHTS.add(new Light(pos,facing,beam));
            matrices.pop();
        }
    }

    private static void pan(MatrixStack matrices, StageBeam beam) {
        if (beam == null || beam.pan() == 0) return;
        matrices.translate(.5f,0,.5f);
        matrices.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(beam.pan()));
        matrices.translate(-.5f,0,-.5f);
    }

    private static void drawBeams(WorldRenderContext context) {
        if (LIGHTS.isEmpty() || context.consumers() == null || WireCoverage.SHADER_PACK.getAsBoolean()) return;
        emit(context.camera().getPos(), new MatrixStack(), context.consumers().getBuffer(BeamLayer.INSTANCE));
    }

    // After shader composition, before the hand clears the scene depth. Shader packs can
    // replace the lightning shader and discard the interpolated alpha of the shaft.
    public static void finishBeams() {
        if (LIGHTS.isEmpty() && LAMPS.isEmpty()) return;
        var client = MinecraftClient.getInstance();
        client.getFramebuffer().beginWrite(false);
        var matrices = new MatrixStack();
        matrices.multiplyPositionMatrix(VIEW);
        if (!LAMPS.isEmpty()) {
            // Iris can leave writes disabled. Without self-occlusion the rear fan covers the lens.
            RenderSystem.depthMask(true);
            // The cabinet VBO has no pack lightmap attributes. Only excess lighting
            // variants need the immediate fallback, which reuses a single allocator.
            if (overflow == null) overflow = new BufferAllocator(65536);
            var buffers = VertexConsumerProvider.immediate(overflow);
            for (Lamp lamp : LAMPS) {
                matrices.push();
                matrices.multiplyPositionMatrix(lamp.model);
                FieldMesh.INSTANCE.drawAfterPack(lamp.mesh, matrices, buffers, lamp.light, lamp.diffuse, lamp.facing);
                matrices.pop();
            }
            buffers.draw();
            LAMPS.clear();
        }
        if (LIGHTS.isEmpty()) return;
        var out = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS, VertexFormats.POSITION_COLOR);
        emit(client.gameRenderer.getCamera().getPos(), matrices, out);
        var data = out.endNullable();
        if (data != null) BeamLayer.INSTANCE.draw(data);
    }

    private static void emit(Vec3d eye, MatrixStack matrices, VertexConsumer out) {
        for (Light light : LIGHTS) {
            var pos = light.pos;
            matrices.push();
            matrices.translate(pos.getX()-eye.x,pos.getY()-eye.y,pos.getZ()-eye.z);
            FieldRenderers.face(matrices, light.facing);
            pan(matrices, light.beam);
            var pose = matrices.peek().getPositionMatrix();
            light.beam.draw((x,y,z,argb) -> out.vertex(pose,x,y,z).color(argb));
            matrices.pop();
        }
        LIGHTS.clear();
    }
}
