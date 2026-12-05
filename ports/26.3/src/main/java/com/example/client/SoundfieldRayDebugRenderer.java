package com.example.client;

import com.example.audio.soundfield.SoundfieldEngine;
import com.example.audio.soundfield.debug.*;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import org.joml.Matrix4f;

/** Draw the immutable acoustic-ray snapshot in its corresponding camera frame. */
public final class SoundfieldRayDebugRenderer {
    private static final RenderStateDataKey<RayDebugSnapshot> RAYS = RenderStateDataKey.create();
    private static final float[] COLOR_DIRECT_OCCLUDED = {1f, 0.31f, 0.31f, 0.95f}; // #FF5050
    private static final float[] COLOR_DIRECT_CLEAR = {0.25f, 1f, 0.5f, 0.95f}; // #40FF80
    private static final float[] COLOR_AMBIENT0 = {0.25f, 0.85f, 1f, 1f};
    private static final float[] COLOR_AMBIENT1 = {0.55f, 0.45f, 1f, 1f};
    private static final float[] COLOR_AMBIENT2 = {1f, 0.55f, 0.2f, 1f};
    /** Scratch for ambient alpha (RGB from static palettes; alpha varies per segment). */
    private static final float[] COLOR_SCRATCH = new float[4];

    private SoundfieldRayDebugRenderer() {}

    public static void register() {
        LevelExtractionEvents.END_EXTRACTION.register(ctx -> ctx.levelState().setData(RAYS,
                RayDebugFlags.isEnabled() ? SoundfieldEngine.get().rayDebugSnapshot() : null));
        LevelRenderEvents.COLLECT_SUBMITS.register(ctx -> {
            var snap = ctx.levelState().getData(RAYS);
            if (snap == null || snap.size() == 0) return;
            var cam = ctx.levelState().cameraRenderState.pos;
            ctx.submitNodeCollector().submitCustomGeometry(ctx.poseStack(), RenderTypes.LINES_TRANSLUCENT, (entry, lines) -> {
                for (var seg : snap.segments()) {
                    float[] rgba = colorFor(seg);
                    drawLine(lines, entry.pose(), entry,
                            (float)(seg.x0()-cam.x), (float)(seg.y0()-cam.y), (float)(seg.z0()-cam.z),
                            (float)(seg.x1()-cam.x), (float)(seg.y1()-cam.y), (float)(seg.z1()-cam.z),
                            rgba[0], rgba[1], rgba[2], rgba[3]);
                }
            });
        });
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
            PoseStack.Pose entry,
            float x0, float y0, float z0, float x1, float y1, float z1,
            float r, float g, float b, float a) {
        float dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        float nx = len > 1e-6f ? dx / len : 0f;
        float ny = len > 1e-6f ? dy / len : 1f;
        float nz = len > 1e-6f ? dz / len : 0f;
        lines.addVertex(mat, x0, y0, z0).setColor(r, g, b, a).setNormal(entry, nx, ny, nz).setLineWidth(1.5f);
        lines.addVertex(mat, x1, y1, z1).setColor(r, g, b, a).setNormal(entry, nx, ny, nz).setLineWidth(1.5f);
    }
}
