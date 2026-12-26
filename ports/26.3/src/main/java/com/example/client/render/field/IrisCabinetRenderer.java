package com.example.client.render.field;

import com.example.client.render.FieldSurfaces;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.backend.opengl.GlBuffer;
import net.fabricmc.fabric.api.client.rendering.v1.FeatureRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhase;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderer;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL43C;
import org.slf4j.LoggerFactory;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Keep the original Iris BE draw and material, with the complete camera-relative geometry prepared on the GPU. */
final class IrisCabinetRenderer implements FeatureRenderer<IrisCabinetRenderer.Entry> {
    private static final FeatureRendererType<Entry> TYPE = FeatureRendererType.create("miningqwq_iris_cabinets");
    private static final SubmitRenderPhase<Entry> SOLID = new SubmitRenderPhase<>(phase -> phase.solid);
    // Shared by the main and Iris-owned shadow dispatchers. Iris 1.11.7 does not close its shadow dispatcher.
    private static final IdentityHashMap<Object, Template> TEMPLATES = new IdentityHashMap<>();
    private static final List<Output> OUTPUTS = new ArrayList<>();
    private static final long BUDGET = 160L << 20;
    private static long reservedBytes, maxBufferBytes;
    private static boolean initialized;
    private static IrisCabinetCompatibility iris;
    private static IrisLocalTransform transform;
    private final List<List<Draw>> groups = new ArrayList<>();

    static void register() { FeatureRendererRegistry.register(TYPE, IrisCabinetRenderer::new); }

    private static boolean available() {
        if (initialized) return transform != null;
        initialized = true;
        try {
            iris = IrisCabinetCompatibility.find(FieldSurfaces.opaqueMesh());
            if (iris == null) return false;
            var gl = GL.getCapabilities();
            if (!(gl.OpenGL43 || (gl.GL_ARB_compute_shader && gl.GL_ARB_shader_storage_buffer_object
                    && gl.GL_ARB_shading_language_420pack)) || gl.glDispatchCompute == 0 || gl.glMemoryBarrier == 0) return false;
            maxBufferBytes = Math.min(BUDGET, GL43C.glGetInteger64(GL43C.GL_MAX_SHADER_STORAGE_BLOCK_SIZE));
            try (var in = IrisCabinetRenderer.class.getResourceAsStream("/assets/miningqwq/shaders/field/iris_cabinet.comp")) {
                if (in == null) return false;
                transform = new IrisLocalTransform(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
        } catch (IOException | RuntimeException | LinkageError ex) {
            LoggerFactory.getLogger("miningqwq").warn("Using streamed Iris cabinet geometry", ex);
        }
        return transform != null;
    }

    record Template(GlBuffer vertices, GlBuffer lighting, int count) {
        void close() { vertices.close(); lighting.close(); }
    }

    private record Draw(PreparedRenderType type, Entry entry) {}

    static final class Output {
        final GlBuffer buffer;
        WeakReference<Entry> owner;
        Template previous;
        final Matrix4f previousPose = new Matrix4f();
        final float[] previousLight = new float[9];
        float brightness, sun;

        Output(long size) {
            buffer = (GlBuffer) RenderSystem.getDevice().createBuffer(() -> "FIELD Iris output", GpuBuffer.USAGE_VERTEX, size);
        }

        boolean contains(Template template, Matrix4f pose, float[] diffuse, float illumination, float direct) {
            return previous == template && previousPose.equals(pose) && brightness == illumination
                    && sun == direct && Arrays.equals(previousLight, diffuse);
        }

        void record(Entry e) {
            previous = e.template;
            previousPose.set(e.pose);
            System.arraycopy(e.diffuse, 0, previousLight, 0, previousLight.length);
            brightness = e.brightness;
            sun = e.sun;
        }

        boolean free() { return owner == null || owner.get() == null; }
    }

    record Entry(Template template, Output output, Matrix4f pose, float[] diffuse, float brightness,
                 float sun, RenderType layer) implements SubmitNode {
        @Override public FeatureRendererType<Entry> featureType() { return TYPE; }
    }

    private static boolean makeRoom(long extra) {
        for (int i = OUTPUTS.size()-1; reservedBytes + extra > BUDGET && i >= 0; i--) {
            var old = OUTPUTS.get(i);
            if (old.free()) {
                reservedBytes -= old.buffer.size();
                old.buffer.close();
                OUTPUTS.remove(i);
            }
        }
        return reservedBytes + extra <= BUDGET;
    }

    private static Template bake(RenderType layer, int count, Supplier<GpuBuffer> metadata, Consumer<VertexConsumer> emit) {
        try (var arena = new ByteBufferBuilder(52 * count)) {
            var builder = new BufferBuilder(arena, PrimitiveTopology.QUADS, layer.format());
            emit.accept(builder);
            try (var data = builder.buildOrThrow()) {
                if (!iris.matches(data.drawState().format()) || data.drawState().vertexCount() != count) return null;
                var gpu = (GlBuffer) RenderSystem.getDevice().createBuffer(() -> "FIELD Iris model",
                        GpuBuffer.USAGE_VERTEX, data.vertexBuffer());
                GpuBuffer lighting = null;
                try {
                    lighting = metadata.get();
                    return new Template(gpu, (GlBuffer) lighting, count);
                } catch (RuntimeException | Error ex) {
                    try { if (lighting != null) lighting.close(); }
                    finally { gpu.close(); }
                    throw ex;
                }
            }
        }
    }

    static boolean trySubmit(SubmitNodeCollector collector, Object mesh, int vertices, Matrix4f model,
                             float[] diffuse, float illumination, float direct,
                             Supplier<GpuBuffer> metadata, Consumer<VertexConsumer> emitLocal) {
        if (vertices <= 0 || vertices % 4 != 0 || !available()) return false;
        long bytes = vertices * 52L;
        if (bytes > maxBufferBytes) return false;
        RenderType layer;
        try { layer = iris.activeLayer(); }
        catch (IllegalAccessException unsupported) { return false; }
        if (layer == null) return false;
        var template = TEMPLATES.get(mesh);
        if (template == null) {
            long modelBytes = bytes + vertices * 4L;
            if (!makeRoom(modelBytes + bytes)) return false;
            template = bake(layer, vertices, metadata, emitLocal);
            if (template == null) return false;
            TEMPLATES.put(mesh, template);
            reservedBytes += modelBytes;
        }
        Output slot = null;
        for (var buffer : OUTPUTS) {
            if (!buffer.free() || buffer.buffer.size() < bytes) continue;
            if (buffer.contains(template, model, diffuse, illumination, direct)) { slot = buffer; break; }
            if (slot == null || slot.buffer.size() > buffer.buffer.size()) slot = buffer;
        }
        if (slot == null) {
            if (!makeRoom(bytes)) return false;
            slot = new Output(bytes);
            OUTPUTS.add(slot);
            reservedBytes += bytes;
        }
        var entry = new Entry(template, slot, new Matrix4f(model), diffuse, illumination, direct, layer);
        slot.owner = new WeakReference<>(entry);
        collector.submitCustom(SOLID, entry);
        return true;
    }

    @Override public void prepareGroup(FeatureFrameContext context, List<Entry> entries, boolean outline) {
        var draws = new ArrayList<Draw>(entries.size());
        groups.add(draws);
        IrisLocalTransform.Batch batch = null;
        try {
            for (var e : entries) {
                if (e.output.owner == null || e.output.owner.get() != e) continue;
                var t = e.template;
                if (!e.output.contains(t, e.pose, e.diffuse, e.brightness, e.sun)) {
                    if (batch == null) batch = transform.new Batch();
                    // FIELD uses a newly built terrain-format buffer, outside beginBlock/endBlock.
                    batch.translate(t.vertices, e.output.buffer, t.lighting, t.count, e.pose,
                            0, 0, 0, e.diffuse, e.brightness, e.sun);
                    e.output.record(e);
                }
                RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).requestIndexCount(t.count / 4 * 6);
                draws.add(new Draw(e.layer.prepare(), e));
            }
        } finally {
            if (batch != null) batch.close();
        }
    }

    @Override public void executeGroup(FeatureFrameContext ctx, OitStage stage, RenderPass pass,
                                       int index, List<Entry> entries, boolean outline) {
        var indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        for (var draw : groups.get(index)) {
            var entry = draw.entry;
            if (entry.output.owner == null) continue;
            var info = new StagedVertexBuffer.ExecuteInfo(entry.output.buffer, null, indices.type(), 0, 0,
                    entry.template.count / 4 * 6, PrimitiveTopology.QUADS);
            draw.type.drawFromBuffer(info, pass);
        }
    }

    @Override public void finishExecute(FeatureFrameContext ctx) {
        for (var group : groups) for (var draw : group) draw.entry.output.owner = null;
        groups.clear();
    }

    @Override public void close() { groups.clear(); }

    static void release() {
        if (!initialized) return;
        RenderSystem.assertOnRenderThread();
        for (var output : OUTPUTS) {
            output.owner = null;
            output.buffer.close();
        }
        OUTPUTS.clear();
        for (var t : TEMPLATES.values()) t.close();
        TEMPLATES.clear();
        if (transform != null) transform.close();
        transform = null;
        iris = null;
        reservedBytes = 0;
        initialized = false;
    }
}
