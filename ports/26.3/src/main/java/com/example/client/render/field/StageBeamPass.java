package com.example.client.render.field;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.minecraft.client.Minecraft;

import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

/** Only the main view gets a shaft. Reuse the scene depth after Iris has composed the world. */
public final class StageBeamPass {
    private StageBeamPass() {}
    private static ByteBufferBuilder staging;
    private static GpuBuffer vertices;

    private static final RenderStateDataKey<List<FieldRenderers.State>> LAMPS = RenderStateDataKey.create();

    // LevelRenderer clears its block entity list immediately after submission.
    static void extract(LevelExtractionContext context) {
        var level = context.levelState();
        List<FieldRenderers.State> lamps = null;
        if (WireCoverage.SHADER_PACK.getAsBoolean()) {
            for (var entity : level.blockEntityRenderStates) {
                if (entity instanceof FieldRenderers.State lamp && lamp.beam != null) {
                    if (lamps == null) lamps = new ArrayList<>();
                    lamps.add(lamp);
                }
            }
        }
        level.setData(LAMPS, lamps == null ? List.of() : lamps);
    }

    static void release() {
        if (staging != null) staging.close();
        if (vertices != null) vertices.close();
        staging = null;
        vertices = null;
    }

    public static void finishBeams() {
        if (!WireCoverage.SHADER_PACK.getAsBoolean()) return;
        var renderer = Minecraft.getInstance().gameRenderer;
        var level = renderer.gameRenderState().levelRenderState;
        var camera = level.cameraRenderState;
        var eye = camera.pos;
        BufferBuilder builder = null;
        for (var lamp : level.getDataOrDefault(LAMPS, List.of())) {
            if (staging == null) staging = new ByteBufferBuilder(256 * 1024);
            if (builder == null) builder = new BufferBuilder(staging, PrimitiveTopology.QUADS, DefaultVertexFormat.POSITION_COLOR);
            var pos = lamp.blockPos;
            var pose = new PoseStack();
            pose.translate(pos.getX()-eye.x, pos.getY()-eye.y, pos.getZ()-eye.z);
            FieldRenderers.face(pose, lamp.facing);
            FieldRenderers.pan(pose, lamp.beam);
            var model = pose.last().pose();
            var out = builder;
            lamp.beam.draw((x,y,z,argb) -> out.addVertex(model,x,y,z).setColor(argb));
        }
        if (builder == null) return;
        try (var mesh = builder.build()) {
            if (mesh == null) return;
            var data = mesh.vertexBuffer();
            var device = RenderSystem.getDevice();
            if (vertices == null || vertices.size() < data.remaining()) {
                if (vertices != null) vertices.close();
                vertices = device.createBuffer(() -> "FIELD stage beams", GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST,
                        2L * Integer.highestOneBit(data.remaining()));
            }
            int count = mesh.drawState().indexCount();
            var indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            var indexBuffer = indices.getBuffer(count);
            var view = RenderSystem.getDynamicUniforms().writeTransform(camera.viewRotationMatrix);
            var target = renderer.mainRenderTarget();
            var encoder = device.createCommandEncoder();
            encoder.writeToBuffer(vertices.slice(0, data.remaining()), data);
            try (var pass = encoder.createRenderPass(() -> "FIELD stage beams", target.getColorTextureView(),
                    Optional.empty(), target.getDepthTextureView(), OptionalDouble.empty())) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(FieldInstallations.SHAFT));
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", view);
                pass.setVertexBuffer(0, vertices.slice());
                pass.setIndexBuffer(indexBuffer, indices.type());
                pass.drawIndexed(count, 1, 0, 0, 0);
            }
            encoder.submit();
        }
    }
}
