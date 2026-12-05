package com.example.client.render.field;

import com.mojang.blaze3d.buffers.Std140Builder;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.fabricmc.fabric.api.client.rendering.v1.FeatureRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhase;
import net.minecraft.client.renderer.DynamicGpuDataStorage;
import net.minecraft.client.renderer.DynamicGpuDataStorageMapped;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderer;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** Vanilla's opaque feature pass draws immutable, model-local surfaces with per-instance lighting. */
final class FieldWorldGeometry implements FeatureRenderer<FieldWorldGeometry.Instance> {
    static final VertexFormat FORMAT = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
            .addAttribute("Color", GpuFormat.RGBA8_UNORM)
            .addAttribute("Normal", GpuFormat.RGB32_FLOAT).build();
    private static final FeatureRendererType<Instance> TYPE = FeatureRendererType.create("miningqwq_field");
    private static final SubmitRenderPhase<Instance> SOLID = new SubmitRenderPhase<>(collection -> collection.solid);
    private static final Identifier SHADER = Identifier.fromNamespaceAndPath("miningqwq", "core/field_surface");
    private static final RenderPipeline PIPELINE = RenderPipelines.register(RenderPipeline.builder(RenderPipelines.MATRICES_FOG_SNIPPET)
            .withLocation(Identifier.fromNamespaceAndPath("miningqwq","pipeline/field_surface"))
            .withVertexShader(SHADER).withFragmentShader(SHADER)
            .withBindGroupLayout(BindGroupLayout.builder().withUniform("FieldLighting", UniformType.UNIFORM_BUFFER).build())
            .withVertexBinding(0, FORMAT).withPrimitiveTopology(PrimitiveTopology.QUADS)
            .withDepthStencilState(DepthStencilState.DEFAULT).withColorTargetState(ColorTargetState.DEFAULT).build());

    static void register() { FeatureRendererRegistry.register(TYPE, FieldWorldGeometry::new); }

    record Instance(FieldMesh.Surface geometry, Matrix4f model, Light light) implements SubmitNode {
        @Override public FeatureRendererType<Instance> featureType() { return TYPE; }
    }

    record Light(float[] diffuse, float brightness, float sun) implements DynamicGpuDataStorage.DynamicGpuData {
        @Override public void write(ByteBuffer buffer) {
            Std140Builder.intoBuffer(buffer)
                    .putVec4(diffuse[2], diffuse[4], diffuse[0], brightness)
                    .putVec4(diffuse[3], diffuse[5], diffuse[1], sun)
                    .putVec4(diffuse[6], diffuse[7], diffuse[8], 0);
        }
    }

    static void submit(SubmitNodeCollector collector, FieldMesh.Surface mesh, Matrix4f pose,
                       float[] diffuse, float illumination, float direct) {
        collector.submitCustom(SOLID, new Instance(mesh, new Matrix4f(pose), new Light(diffuse, illumination, direct)));
    }

    private record Draw(FieldMesh.Surface mesh, GpuBufferSlice transform, GpuBufferSlice lighting) {}
    private final List<List<Draw>> groups = new ArrayList<>();
    private final DynamicGpuDataStorageMapped<Light> lights =
            new DynamicGpuDataStorageMapped<>("FIELD directional lighting", 3 * 16, GpuBuffer.USAGE_UNIFORM, 64);

    @Override public void prepareGroup(FeatureFrameContext context, List<Instance> instances, boolean outline) {
        var draws = new ArrayList<Draw>(instances.size());
        var view = RenderSystem.getModelViewMatrixCopy();
        var sequential = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        for (Instance instance : instances) {
            var mesh = instance.geometry;
            mesh.upload();
            sequential.requestIndexCount(mesh.indexCount());
            var transform = RenderSystem.getDynamicUniforms().writeTransform(view.mul(instance.model, new Matrix4f()));
            draws.add(new Draw(mesh, transform, lights.writeData(instance.light)));
        }
        groups.add(draws);
    }

    @Override public void executeGroup(FeatureFrameContext context, OitStage stage, RenderPass pass,
                                       int group, List<Instance> instances, boolean outline) {
        var indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        pass.setPipeline(RenderSystem.getCompiledPipeline(PIPELINE));
        pass.disableScissor();
        RenderSystem.bindDefaultUniforms(pass);
        pass.setIndexBuffer(indices.getBuffer(), indices.type());
        for (var draw : groups.get(group)) {
            pass.setUniform("DynamicTransforms", draw.transform);
            pass.setUniform("FieldLighting", draw.lighting);
            pass.setVertexBuffer(0, draw.mesh.buffer.slice());
            pass.drawIndexed(draw.mesh.indexCount(), 1, 0, 0, 0);
        }
    }

    @Override public void finishExecute(FeatureFrameContext context) {
        groups.clear();
        lights.endFrame();
    }

    @Override public void close() {
        groups.clear();
        lights.close();
        FieldMesh.INSTANCE.releaseGpuBuffers();
    }
}
