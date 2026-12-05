package com.example.client;

import com.example.audio.soundfield.SoundfieldEngine;
import com.example.audio.soundfield.debug.RayDebugFlags;
import com.example.audio.soundfield.debug.RayDebugSegment;
import com.example.audio.soundfield.debug.RayDebugSnapshot;
import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.ShaderProgramKeys;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.BufferRenderer;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * World overlay: draws soundfield ray-debug segments (direct + ambient bounces).
 * Registered on {@link WorldRenderEvents#AFTER_TRANSLUCENT}. Never throws into world render.
 */
public final class SoundfieldRayDebugRenderer {
    private static final Logger LOGGER = LoggerFactory.getLogger(SoundfieldRayDebugRenderer.class);
    /** Log render failures once per session (spec: once per failure class). */
    private static final AtomicBoolean RENDER_ERROR_LOGGED = new AtomicBoolean(false);

    private static final float[] COLOR_DIRECT_OCCLUDED = {1f, 0.31f, 0.31f, 0.95f}; // #FF5050
    private static final float[] COLOR_DIRECT_CLEAR = {0.25f, 1f, 0.5f, 0.95f}; // #40FF80
    private static final float[] COLOR_AMBIENT0 = {0.25f, 0.85f, 1f, 1f};
    private static final float[] COLOR_AMBIENT1 = {0.55f, 0.45f, 1f, 1f};
    private static final float[] COLOR_AMBIENT2 = {1f, 0.55f, 0.2f, 1f};
    /** Scratch for ambient alpha (RGB from static palettes; alpha varies per segment). */
    private static final float[] COLOR_SCRATCH = new float[4];

    private SoundfieldRayDebugRenderer() {}

    public static void register() {
        WorldRenderEvents.AFTER_TRANSLUCENT.register(SoundfieldRayDebugRenderer::onWorldRender);
    }

    private static void onWorldRender(WorldRenderContext context) {
        if (!RayDebugFlags.isEnabled()) {
            return;
        }
        try {
            RayDebugSnapshot snap = SoundfieldEngine.get().rayDebugSnapshot();
            if (snap == null || snap.size() == 0) {
                return;
            }
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null || client.world == null || client.player == null) {
                return;
            }
            Vec3d cam = context.camera().getPos();
            MatrixStack matrices = context.matrixStack();
            if (matrices == null) {
                return;
            }

            matrices.push();
            try {
                MatrixStack.Entry entry = matrices.peek();
                Matrix4f mat = entry.getPositionMatrix();

                VertexConsumerProvider consumers = context.consumers();
                if (consumers != null) {
                    VertexConsumer lines = consumers.getBuffer(RenderLayer.getLines());
                    for (RayDebugSegment seg : snap.segments()) {
                        float[] rgba = colorFor(seg);
                        drawLine(lines, mat, entry,
                                (float) (seg.x0() - cam.x), (float) (seg.y0() - cam.y), (float) (seg.z0() - cam.z),
                                (float) (seg.x1() - cam.x), (float) (seg.y1() - cam.y), (float) (seg.z1() - cam.z),
                                rgba[0], rgba[1], rgba[2], rgba[3]);
                    }
                    if (consumers instanceof VertexConsumerProvider.Immediate immediate) {
                        immediate.draw(RenderLayer.getLines());
                    }
                } else {
                    drawWithTessellator(snap, cam, mat, entry);
                }
            } finally {
                matrices.pop();
            }
        } catch (Throwable t) {
            // never break world render; log once per failure class (session)
            if (RENDER_ERROR_LOGGED.compareAndSet(false, true)) {
                LOGGER.error("[SoundfieldRayDebug] render error: " + t);
            }
        }
    }

    private static void drawWithTessellator(RayDebugSnapshot snap, Vec3d cam, Matrix4f mat, MatrixStack.Entry entry) {
        RenderSystem.setShader(ShaderProgramKeys.RENDERTYPE_LINES);
        RenderSystem.lineWidth(1.5f);
        Tessellator tess = Tessellator.getInstance();
        BufferBuilder buf = tess.begin(VertexFormat.DrawMode.LINES, VertexFormats.LINES);
        for (RayDebugSegment seg : snap.segments()) {
            float[] rgba = colorFor(seg);
            drawLine(buf, mat, entry,
                    (float) (seg.x0() - cam.x), (float) (seg.y0() - cam.y), (float) (seg.z0() - cam.z),
                    (float) (seg.x1() - cam.x), (float) (seg.y1() - cam.y), (float) (seg.z1() - cam.z),
                    rgba[0], rgba[1], rgba[2], rgba[3]);
        }
        BufferRenderer.drawWithGlobalProgram(buf.end());
    }

    /**
     * Returns static palette arrays for DIRECT (immutable RGB+A). For ambient, fills
     * {@link #COLOR_SCRATCH} with palette RGB and per-segment alpha (no per-call allocation).
     */
    private static float[] colorFor(RayDebugSegment seg) {
        if (seg.kind() == RayDebugSegment.Kind.DIRECT) {
            return seg.occluded() ? COLOR_DIRECT_OCCLUDED : COLOR_DIRECT_CLEAR;
        }
        // ambient: bounce0 cyan → higher purple/orange
        int b = Math.max(0, seg.bounce());
        float a = seg.hit() ? (seg.visualPass() ? 0.35f : 0.65f) : (seg.visualPass() ? 0.12f : 0.22f);
        float[] base = b == 0 ? COLOR_AMBIENT0 : (b == 1 ? COLOR_AMBIENT1 : COLOR_AMBIENT2);
        COLOR_SCRATCH[0] = base[0];
        COLOR_SCRATCH[1] = base[1];
        COLOR_SCRATCH[2] = base[2];
        COLOR_SCRATCH[3] = b >= 2 ? a * 0.9f : a;
        return COLOR_SCRATCH;
    }

    private static void drawLine(VertexConsumer lines, Matrix4f mat,
            MatrixStack.Entry entry,
            float x0, float y0, float z0, float x1, float y1, float z1,
            float r, float g, float b, float a) {
        float dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        float nx = len > 1e-6f ? dx / len : 0f;
        float ny = len > 1e-6f ? dy / len : 1f;
        float nz = len > 1e-6f ? dz / len : 0f;
        lines.vertex(mat, x0, y0, z0).color(r, g, b, a).normal(entry, nx, ny, nz);
        lines.vertex(mat, x1, y1, z1).color(r, g, b, a).normal(entry, nx, ny, nz);
    }
}
